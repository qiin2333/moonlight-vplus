package com.vplus.xrprobe.p5;

import android.app.Activity;
import android.graphics.*;
import android.media.*;
import android.opengl.*;
import android.os.*;
import android.view.Surface;
import android.widget.ImageView;
import com.limelight.xr.ui.SpatialLayers;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

// Standalone Android test. No OpenXR session, host, networking or access to V+ app data.
public final class Probe extends Activity {
    private native boolean setup();
    private native int draw(int texture,float[] transform,boolean reduced,boolean reset);
    private native int percentile();
    private ImageView display;
    private android.widget.TextView result;
    private final SpatialLayers painter = new SpatialLayers(true);
    private final StringBuilder report = new StringBuilder();

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        display=new ImageView(this);
        display.setBackgroundColor(0xff131419);
        android.widget.LinearLayout body = new android.widget.LinearLayout(this);
        body.setOrientation(android.widget.LinearLayout.VERTICAL);
        result = new android.widget.TextView(this);
        result.setGravity(android.view.Gravity.CENTER);
        result.setTextColor(0xffff8fa3);
        result.setText("V+   本地视频测试中，请保持应用在前台");
        body.addView(display,new android.widget.LinearLayout.LayoutParams(-1,0,1));
        body.addView(result);
        setContentView(body);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        new Thread(()->{
            try {
                runProbe();
            } catch(Throwable t) {
                report.append("ERROR ").append(android.util.Log.getStackTraceString(t));
            }
            try(FileOutputStream f=openFileOutput("report.txt",0)){
                f.write(report.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } catch(IOException ignored){}
            runOnUiThread(()->{
                getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                result.setText(report.toString().contains("PASS") ?
                    "400 帧绘制通过，横线表示无数据。按返回键退出" : "测试未通过，请查看报告");
            });
        },"XR-probe").start();
    }

    private void panel(int[] data,boolean save) throws IOException {
        Bitmap b=Bitmap.createBitmap(864,456,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(b);
        c.scale(1,-1,432,228);
        c.drawColor(0xff131419);
        c.drawBitmap(painter.draw(data),0,0,null);
        if(save)try(FileOutputStream out=openFileOutput("phone.png",0)){
            b.compress(Bitmap.CompressFormat.PNG,100,out);
        }
        runOnUiThread(()->display.setImageBitmap(b));
    }

    private void runProbe() throws Exception {
        System.loadLibrary("probe");
        int[] data=new int[22];
        Arrays.fill(data,-1);
        data[0]=5;
        data[20]=1;
        panel(data,false);
        EGLDisplay d=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        EGL14.eglInitialize(d,null,0,null,0);
        EGLConfig[] cfg=new EGLConfig[1];
        EGL14.eglChooseConfig(d,new int[]{EGL14.EGL_SURFACE_TYPE,EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RENDERABLE_TYPE,64,EGL14.EGL_NONE},0,cfg,0,1,new int[1],0);
        EGLContext ctx=EGL14.eglCreateContext(d,cfg[0],EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION,3,EGL14.EGL_NONE},0);
        EGLSurface pb=EGL14.eglCreatePbufferSurface(d,cfg[0],new int[]{EGL14.EGL_WIDTH,1,
                EGL14.EGL_HEIGHT,1,EGL14.EGL_NONE},0);
        EGL14.eglMakeCurrent(d,pb,pb,ctx);
        if(!setup())throw new IOException("GLES setup");
        int[] name=new int[1];
        GLES30.glGenTextures(1,name,0);
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,name[0]);
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES30.GL_TEXTURE_MIN_FILTER,GLES30.GL_LINEAR);
        SurfaceTexture st=new SurfaceTexture(name[0]);
        st.setDefaultBufferSize(1920,1080);
        HandlerThread handler=new HandlerThread("Ready");
        handler.start();
        Semaphore ready=new Semaphore(0);
        AtomicLong stamp=new AtomicLong();
        st.setOnFrameAvailableListener(t->{stamp.set(System.nanoTime());ready.release();},new Handler(handler.getLooper()));
        Surface surface=new Surface(st);
        MediaExtractor input=new MediaExtractor();
        try(android.content.res.AssetFileDescriptor file=getAssets().openFd("test.mp4")){
            input.setDataSource(file.getFileDescriptor(),file.getStartOffset(),file.getLength());
        }
        input.selectTrack(0);
        MediaFormat format=input.getTrackFormat(0);
        MediaCodec codec=MediaCodec.createDecoderByType("video/avc");
        report.append(codec.getName()).append(" ").append(GLES30.glGetString(GLES30.GL_RENDERER)).append("\n");
        codec.configure(format,surface,null,0);
        codec.start();
        MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
        float[] matrix=new float[16];
        int sent=0,received=0;
        long base=System.nanoTime(),wait=0,start=0;
        int samples=0;
        long[] queued = new long[420];
        long decode = 0;
        int outputs = 0;
        int[] previous = new int[2];
        boolean[] changed = new boolean[2];
        java.nio.ByteBuffer patch = java.nio.ByteBuffer.allocateDirect(96*96*4);
        try {
            // ABBA order. Discard the first 10 frames of each 100-frame block.
            while(received<400){
                if(System.nanoTime()-base>90000000000L)throw new IOException("Timeout at "+received);
                if(sent<420 && input.getSampleTime()>=0 && System.nanoTime()-base>=sent*1000000000L/60){
                    int slot=codec.dequeueInputBuffer(0);
                    if(slot>=0){
                        int len=input.readSampleData(codec.getInputBuffer(slot),0);
                        queued[sent]=System.nanoTime();
                        codec.queueInputBuffer(slot,0,len,input.getSampleTime(),0);
                        input.advance();
                        sent++;
                    }
                }
                int out=codec.dequeueOutputBuffer(info,1500);
                if(out<0)continue;
                int frame=(int)Math.round(info.presentationTimeUs*60/1e6);
                long queueTime=frame>=0 && frame<sent?System.nanoTime()-queued[frame]:-1;
                codec.releaseOutputBuffer(out,true);
                if(!ready.tryAcquire(1,TimeUnit.SECONDS))throw new IOException("No frame");
                long now=System.nanoTime();
                int n=received%100;
                if(n==10){wait=0;start=now;outputs=0;decode=0;}
                if(queueTime>=0){decode+=queueTime;outputs++;}
                wait+=now-stamp.get();
                st.updateTexImage();
                st.getTransformMatrix(matrix);
                boolean reduced=received>=100 && received<300;
                samples=draw(name[0],matrix,reduced,n==10);
                if(samples<0)throw new IOException("Draw failed");
                // Diagnostic only. Read a moving part of testsrc2 outside the timed window.
                if(n==1 || n==99){
                    int index=reduced?1:0;
                    GLES30.glReadPixels(0,reduced?768:984,96,96,GLES30.GL_RGBA,GLES30.GL_UNSIGNED_BYTE,patch);
                    if(GLES30.glGetError()!=GLES30.GL_NO_ERROR)throw new IOException("Readback");
                    int hash=patch.hashCode();
                    if(n==1)previous[index]=hash;
                    else changed[index]|=previous[index]!=hash;
                }
                received++;
                if(n==99){
                    data[1]=received/100;
                    data[2]=Math.round(89e9f/(now-start));
                    data[6]=percentile();
                    data[9]=reduced?864:1080;
                    data[12]=(int)(wait/90000);
                    data[16]=outputs==0?-1:(int)(decode/outputs/1000);
                    report.append("height=").append(data[9]).append(" latch_fps=").append(data[2])
                        .append(" gpu_samples=").append(samples).append(" gpu_p95_us=").append(data[6])
                        .append(" queue_to_output_avg_us=").append(data[16])
                        .append(" notify_avg_us=").append(data[12]).append("\n");
                    panel(data,received==400);
                }
            }
            if(!changed[0]||!changed[1])throw new IOException("Unchanged output");
            report.append("PASS 400 frames\n");
        } finally {
            codec.stop();codec.release();input.release();surface.release();st.release();handler.quitSafely();
            EGL14.eglMakeCurrent(d,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT);
            EGL14.eglDestroySurface(d,pb);EGL14.eglDestroyContext(d,ctx);EGL14.eglTerminate(d);
        }
    }
}
