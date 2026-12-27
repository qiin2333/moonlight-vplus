package com.limelight.binding.video

import android.app.Activity
import android.media.MediaCodec
import android.os.Build
import android.os.HandlerThread
import android.os.SystemClock
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.limelight.nvstream.jni.MoonBridge
import com.limelight.preferences.PreferenceConfiguration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.R)
class CodecRecoveryStopTest {
    @Test
    fun stopReleasesRecoveryWaiterAndAllowsAnotherDecoderToStart() {
        withRendererSurface { activity, holder ->
            val crash = AtomicReference<Exception>()

            withRunningRenderer(activity, holder, crash) { renderer ->
                val recovery = RecoveryFault(renderer)
                // Retire the timing participant without relying on a vendor codec exception
                // or on the order in which Android dispatches its callbacks.
                recovery.retireTimingThread()
                assertTrue("Failed to request a reset for the running decoder", recovery.publishReset())
                val waiter = RecoveryWorker(recovery::runOnInputThread)
                assertTrue("Input worker never reached the recovery wait", waiter.awaitWaiting())

                renderer.prepareForStop()
                assertTrue("The existing waiter did not finish recovery", waiter.result())

                assertFalse("A stopped renderer cannot queue a reset", recovery.publishReset())
                assertFalse(
                    "A late recovery attempt must not quiesce a stopped renderer",
                    RecoveryWorker(recovery::runOnInputThread).result(),
                )
            }

            // A new session can then start its own timing controller on the same output
            // surface after teardown releases the codec.
            withRunningRenderer(activity, holder, crash) { }
            assertNull("Unexpected codec crash", crash.get())
        }
    }

    @Test
    fun extremeResumeRejectsResetFromRetiredDecoder() {
        withRendererSurface { activity, holder ->
            val crash = AtomicReference<Exception>()

            withRunningRenderer(activity, holder, crash) { renderer ->
                val retired = RecoveryFault(renderer)
                val oldDecoder = retired.currentDecoder()

                // Extreme Resume stops and releases the codec while keeping the renderer.
                // Hold the old request source across both lifecycle transitions to model
                // an output worker that has already passed its initial stop check.
                renderer.setRenderTarget(null)
                renderer.pauseProcessing()
                assertFalse("The released decoder cannot queue a reset while paused", retired.publishReset())

                renderer.setRenderTarget(holder)
                renderer.resumeProcessing()
                val resumed = RecoveryFault(renderer)
                assertNotSame("Resume must create a new MediaCodec", oldDecoder, resumed.currentDecoder())
                assertFalse("The retired decoder cannot reset the replacement", retired.publishReset())
                assertTrue("No old reset should remain pending after resume", resumed.hasNoRequest())
                assertTrue("The replacement decoder can still request a reset", resumed.publishReset())
                assertFalse("A retired worker cannot join the replacement's recovery", RecoveryWorker(retired::runOnInputThread).result())
            }
            assertNull("Unexpected codec crash", crash.get())
        }
    }

    @Test
    fun extremeResumeDoesNotShareInputQueuesWithRetiredDecoder() {
        withRendererSurface { activity, holder ->
            val crash = AtomicReference<Exception>()

            withRunningRenderer(activity, holder, crash) { renderer ->
                val retired = RecoveryFault(renderer)
                // Stop feeding the old queue so its input poll stays in flight through resume.
                retired.retireCallbackThread()
                val oldInputs = retired.inputQueue()
                oldInputs.clear()
                val oldWorker = RecoveryWorker(retired::fetchInput)
                assertTrue("Input worker never entered the old queue's poll", oldWorker.awaitWaiting())

                renderer.setRenderTarget(null)
                renderer.pauseProcessing()
                renderer.setRenderTarget(holder)
                renderer.resumeProcessing()

                val current = RecoveryFault(renderer)
                assertNotSame("Resume must use a fresh input queue", oldInputs, current.inputQueue())
                assertTrue("Replacement decoder did not provide an input buffer", current.fetchInput())
                val newBuffer = current.cachedInput()
                assertTrue("Old input poll lost its test index", oldInputs.offer(0))
                assertFalse("An old input poll must fail after resume", oldWorker.result())
                assertSame("The retired worker changed the replacement input buffer", newBuffer, current.cachedInput())
                assertNull("The retired worker cached a buffer after resume", retired.cachedInput())
            }

            assertNull("Unexpected codec crash", crash.get())
        }
    }

    private fun withRendererSurface(test: (Activity, SurfaceHolder) -> Unit) {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            lateinit var activity: Activity
            val surface = CompletableFuture<SurfaceHolder>()
            scenario.onActivity {
                activity = it
                val view = SurfaceView(it)
                view.holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        surface.complete(holder)
                    }

                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                    override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
                })
                it.setContentView(view)
            }
            test(activity, surface.get(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        }
    }

    private fun withRunningRenderer(
        activity: Activity,
        surface: SurfaceHolder,
        crash: AtomicReference<Exception>,
        test: (MediaCodecDecoderRenderer) -> Unit,
    ) {
        val glRenderer = ""
        MediaCodecHelper.initialize(activity, glRenderer)
        val preferences = PreferenceConfiguration().apply {
            width = 640
            height = 360
            fps = 30
            framePacing = PreferenceConfiguration.FRAME_PACING_BALANCED
        }
        val renderer = MediaCodecDecoderRenderer(
            activity, preferences, { crash.set(it) }, 0, false, false, false,
            glRenderer, NO_PERF_OVERLAY, {},
        )
        try {
            renderer.setRenderTarget(surface)
            assertEquals(0, renderer.setup(MoonBridge.VIDEO_FORMAT_H264, 640, 360, 30))
            renderer.start()
            test(renderer)
        } finally {
            try {
                renderer.stop()
            } finally {
                renderer.cleanup()
            }
        }
    }

    /**
     * Keep fault injection in the test APK. This models pending recovery and a retired timing
     * thread while the methods under test still run the renderer's real Android stop path.
     */
    private class RecoveryFault(private val renderer: MediaCodecDecoderRenderer) {
        // Snapshot the same source that a codec worker would keep across a pause.
        private val source = field("codecGeneration").get(renderer)!!
        private val type = generationField("recoveryType").get(source) as AtomicInteger
        private val none = field("CR_RECOVERY_TYPE_NONE").getInt(null)
        private val reset = field("CR_RECOVERY_TYPE_RESET").getInt(null)
        private val input = field("CR_FLAG_INPUT_THREAD").getInt(null)
        private val request = renderer.javaClass.getDeclaredMethod(
            "requestCodecRecovery", source.javaClass, Int::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        private val recover = renderer.javaClass.getDeclaredMethod(
            "doCodecRecoveryIfRequired", Int::class.javaPrimitiveType, source.javaClass,
        ).apply { isAccessible = true }

        private val fetch = renderer.javaClass.getDeclaredMethod(
            "fetchNextInputBuffer", source.javaClass,
        ).apply { isAccessible = true }

        fun retireTimingThread() {
            val pacing = field("framePacingController").get(renderer) as FramePacingController
            pacing.prepareForStop()
            pacing.joinThreads()
        }

        fun retireCallbackThread() {
            val callbackThread = field("codecCallbackThread").get(renderer) as HandlerThread
            assertTrue(callbackThread.quitSafely())
            callbackThread.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS))
            assertFalse(callbackThread.isAlive)
        }

        @Suppress("UNCHECKED_CAST")
        fun inputQueue(): ArrayBlockingQueue<Int> =
            generationField("availableInputBuffers").get(source) as ArrayBlockingQueue<Int>

        fun fetchInput(): Boolean = fetch.invoke(renderer, source) as Boolean

        fun cachedInput(): Any? = generationField("nextInputBuffer").get(source)

        fun currentDecoder(): MediaCodec = field("videoDecoder").get(renderer) as MediaCodec

        fun publishReset(): Boolean = request.invoke(renderer, source, reset) as Boolean

        fun hasNoRequest(): Boolean = type.get() == none

        fun runOnInputThread(): Boolean = recover.invoke(renderer, input, source) as Boolean

        private fun generationField(name: String) = source.javaClass.getDeclaredField(name).apply {
            isAccessible = true
        }

        private fun field(name: String) = renderer.javaClass.getDeclaredField(name).apply {
            isAccessible = true
        }
    }

    private class RecoveryWorker(action: () -> Boolean) {
        private val task = FutureTask(action)
        private val thread = Thread(task, "Test codec input worker").apply {
            isDaemon = true
            start()
        }

        fun awaitWaiting(): Boolean {
            val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS)
            while (thread.isAlive && SystemClock.elapsedRealtime() < deadline) {
                if (thread.state == Thread.State.TIMED_WAITING) return true
                SystemClock.sleep(5)
            }
            return false
        }

        fun result(): Boolean = try {
            task.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            throw AssertionError("Codec input worker did not leave recovery before the deadline", e)
        }
    }

    private companion object {
        const val TIMEOUT_SECONDS = 5L
        val NO_PERF_OVERLAY = object : PerfOverlayListener {
            override fun onPerfUpdateV(performanceInfo: PerformanceInfo) = Unit
            override fun onPerfUpdateWG(performanceInfo: PerformanceInfo) = Unit
            override fun onVideoFrameLoss(framesLost: Int, frameNumber: Int) = Unit
            override fun isPerfOverlayVisible() = false
        }
    }
}
