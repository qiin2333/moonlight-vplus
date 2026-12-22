package com.limelight.binding.video

import android.app.Activity
import android.os.Build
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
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
            val holder = surface.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            val crash = AtomicReference<Exception>()

            withRunningRenderer(activity, holder, crash) { renderer ->
                val recovery = RecoveryFault(renderer)
                // Retire the timing participant without relying on a vendor codec exception
                // or on the order in which Android dispatches its callbacks.
                recovery.retireTimingThread()
                recovery.publishReset()
                val waiter = RecoveryWorker(recovery)
                assertTrue("Input worker never reached the recovery wait", waiter.awaitWaiting())

                renderer.prepareForStop()
                assertTrue("The existing waiter did not finish recovery", waiter.result())

                // A callback that passed its initial stop check can publish a reset after
                // prepareForStop() clears the request. Native teardown would join this worker.
                recovery.publishReset()
                assertFalse(
                    "A late recovery request must not quiesce a stopped renderer",
                    RecoveryWorker(recovery).result(),
                )
            }

            // setup() configures and starts a real MediaCodec. A new session can then start its
            // own timing controller on the same output surface after teardown releases the codec.
            withRunningRenderer(activity, holder, crash) { }
            assertNull("Unexpected codec crash", crash.get())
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
        private val type = field("codecRecoveryType").get(renderer) as AtomicInteger
        private val reset = field("CR_RECOVERY_TYPE_RESET").getInt(null)
        private val input = field("CR_FLAG_INPUT_THREAD").getInt(null)
        private val recover = renderer.javaClass.getDeclaredMethod(
            "doCodecRecoveryIfRequired", Int::class.javaPrimitiveType,
        ).apply { isAccessible = true }

        fun retireTimingThread() {
            val pacing = field("framePacingController").get(renderer) as FramePacingController
            pacing.prepareForStop()
            pacing.joinThreads()
        }

        fun publishReset() = type.set(reset)

        fun runOnInputThread(): Boolean = recover.invoke(renderer, input) as Boolean

        private fun field(name: String) = renderer.javaClass.getDeclaredField(name).apply {
            isAccessible = true
        }
    }

    private class RecoveryWorker(fault: RecoveryFault) {
        private val task = FutureTask(fault::runOnInputThread)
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
