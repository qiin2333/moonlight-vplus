package com.limelight.xr;

import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import android.util.Log;

import org.tensorflow.lite.DataType;
import org.tensorflow.lite.Interpreter;

import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Render thread exchanges only small buffers. The interpreter lives on one CPU worker. */
public final class DepthEngine implements AutoCloseable {
    static final int PIXELS = 256 * 256;
    private final AssetManager assets;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "VPlus-ZipDepth"));
    private byte[] pending = new byte[PIXELS * 4];
    private final byte[] published = new byte[PIXELS * 2];
    private long queued, ready;
    private boolean busy, failed, closed;
    private int generation;
    private Model model;

    public DepthEngine(AssetManager assets) { this.assets = assets; }

    // stamp > 0: replace the pending frame. stamp == 0: poll. stamp < 0: cancel.
    // A mapped PBO is valid only during this call, never retain its address.
    public synchronized long exchange(ByteBuffer buffer, long stamp) {
        if (closed) return -1;
        if (stamp < 0) {
            generation++;
            queued = ready = 0;
            failed = false;
            worker.execute(this::releaseModel);
            return 0;
        }
        if (failed) return -1;
        if (stamp == 0) {
            long result = ready;
            if (result != 0) {
                buffer.rewind();
                buffer.put(published);
            }
            ready = 0;
            return result;
        }
        buffer.get(pending);
        queued = stamp;
        if (!busy) schedule();
        return 0;
    }

    private void schedule() {
        busy = true;
        int token = generation;
        worker.execute(() -> infer(token));
    }

    private void infer(int token) {
        try {
            synchronized (this) { if (token != generation) return; }
            if (model == null) model = new Model(assets);
            long stamp;
            synchronized (this) {
                if (token != generation) return;
                stamp = queued;
                queued = 0;
                byte[] spare = model.rgba;
                model.rgba = pending;
                pending = spare;
            }
            long before = System.nanoTime();
            model.run(stamp);
            long elapsed = System.nanoTime() - before;
            if (++model.count % 60 == 1) {
                Log.i("VPlusXR", "ZipDepth map " + model.count + ", worker " + elapsed / 1000000f
                        + " ms, sample to result " + (System.nanoTime() - stamp) / 1000000f + " ms");
            }
            synchronized (this) {
                if (token != generation) return;
                System.arraycopy(model.map, 0, published, 0, published.length);
                ready = stamp;
            }
        } catch (IOException | RuntimeException | LinkageError | OutOfMemoryError e) {
            Log.e("VPlusXR", "Depth disabled for this attempt", e);
            synchronized (this) { if (token == generation) failed = true; }
            releaseModel();
        } finally {
            synchronized (this) {
                busy = false;
                if (!closed && !failed && queued != 0) schedule();
            }
        }
    }

    private void releaseModel() {
        if (model != null) {
            model.interpreter.close();
            model = null;
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        exchange(null, -1);
        closed = true;
        worker.shutdown();
    }

    private static final class Model {
        final Interpreter interpreter;
        byte[] rgba = new byte[PIXELS * 4];
        final byte[] map = new byte[PIXELS * 2]; // R: relative inverse depth, G: source luma
        final float[] rgb = new float[PIXELS * 3];
        final float[] depth = new float[PIXELS];
        final float[] samples = new float[1024];
        final ByteBuffer input = ByteBuffer.allocateDirect(PIXELS*12).order(ByteOrder.nativeOrder());
        final ByteBuffer output = ByteBuffer.allocateDirect(PIXELS*4).order(ByteOrder.nativeOrder());
        float low, high;
        long previous;
        int count;

        Model(AssetManager assets) throws IOException {
            try (AssetFileDescriptor fd = assets.openFd("zipdepth_256_int8dr.tflite");
                 FileInputStream file = fd.createInputStream()) {
                ByteBuffer bytes = file.getChannel().map(FileChannel.MapMode.READ_ONLY,
                        fd.getStartOffset(), fd.getLength());
                Interpreter.Options options = new Interpreter.Options();
                options.setNumThreads(2);
                options.setUseXNNPACK(true);
                interpreter = new Interpreter(bytes, options);
            }
            if (!Arrays.equals(interpreter.getInputTensor(0).shape(), new int[]{1,256,256,3})
                    || interpreter.getInputTensor(0).dataType() != DataType.FLOAT32
                    || interpreter.getOutputTensor(0).numElements() != PIXELS
                    || interpreter.getOutputTensor(0).dataType() != DataType.FLOAT32) {
                interpreter.close();
                throw new IOException("Unexpected ZipDepth tensor format");
            }
        }

        void run(long stamp) {
            int change = 0;
            for (int i = 0; i < PIXELS; i++) {
                int r = rgba[4*i]&255, g = rgba[4*i+1]&255, b = rgba[4*i+2]&255;
                rgb[3*i] = r/255f;
                rgb[3*i+1] = g/255f;
                rgb[3*i+2] = b/255f;
                int luma = (54*r + 183*g + 19*b) >> 8;
                change += Math.abs(luma - (map[i*2+1]&255));
                map[i*2+1] = (byte)luma;
            }
            input.rewind();
            input.asFloatBuffer().put(rgb);
            output.rewind();
            interpreter.run(input, output);
            output.rewind();
            output.asFloatBuffer().get(depth);
            // A sparse percentile range rejects sky/HUD outliers. Clear history on a cut.
            for (int i=0; i<samples.length; i++) samples[i] = depth[(i/32*8+4)*256 + i%32*8+4];
            Arrays.sort(samples);
            float lo = samples[20], hi = samples[1003];
            boolean cut = previous == 0 || stamp-previous > 250_000_000L || change > 40*PIXELS;
            previous = stamp;
            low = cut ? lo : low + .25f*(lo-low);
            high = cut ? hi : high + .25f*(hi-high);
            float scale = 255f / Math.max(.0001f, high-low);
            for (int i=0; i<PIXELS; i++) {
                if (!Float.isFinite(depth[i])) throw new IllegalStateException("Invalid depth");
                float value = high-low < .0001f ? 128 : Math.max(0f, Math.min(255f, (depth[i]-low)*scale));
                int last = map[i*2]&255;
                if (!cut && Math.abs(value-last)<32) value = .65f*value + .35f*last;
                map[i*2] = (byte)(value + .5f);
            }
        }
    }
}
