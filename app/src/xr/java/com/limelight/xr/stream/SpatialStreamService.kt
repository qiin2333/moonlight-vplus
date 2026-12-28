package com.limelight.xr.stream

import android.app.Service
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.*
import android.view.Display
import android.view.Surface
import com.limelight.Game
import com.limelight.binding.PlatformBinding
import com.limelight.nvstream.*
import com.limelight.nvstream.av.audio.AudioRenderer
import com.limelight.nvstream.http.*
import com.limelight.nvstream.jni.MoonBridge
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

internal const val OPEN = 1
internal const val POINTER = 2
internal const val RATE = 3
internal const val CLOSE = 4

// MoonBridge and common-c hold one set of global callbacks per process.
class SpatialStreamService : Service() {
    private val worker = HandlerThread("XR-SideControl").apply { start() }
    private val handler = Handler(worker.looper) { handle(it); true }
    private val messenger = Messenger(handler)
    private var connection: NvConnection? = null
    private var surface: Surface? = null
    private var decoder: SideDecoder? = null
    private var held: Byte = 0
    private var client: IBinder? = null
    override fun onBind(intent: Intent) = messenger.binder

    private fun handle(msg: Message) {
        if (msg.what == OPEN) {
            close()
            client = msg.replyTo.binder
            try {
                open(msg.data, msg.replyTo)
            } catch (e: Exception) {
                android.util.Log.w("VPlusXR", "Secondary stream unavailable", e)
                fail(msg.replyTo)
            }
        } else if (client == msg.replyTo.binder) {
            when (msg.what) {
                CLOSE -> close()
                RATE -> decoder?.fps = msg.arg1.coerceIn(6, 24)
                POINTER -> pointer(msg.arg1 shr 16, msg.arg1 and 65535, msg.arg2.toByte())
            }
        }
    }

    private fun pointer(x: Int, y: Int, button: Byte) {
        val stream = connection ?: return
        if (x >= 0) stream.sendMousePosition(x.toShort(), y.toShort(), 1280, 720)
        if (held == button) return
        if (held.toInt() != 0) stream.sendMouseButtonUp(held)
        if (button.toInt() != 0) stream.sendMouseButtonDown(button)
        held = button
    }

    private fun fail(reply: Messenger, reason: Int = -1) {
        handler.post {
            if (client == reply.binder) {
                runCatching { reply.send(Message.obtain(null, reason)) }
                close()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun open(data: Bundle, reply: Messenger) {
        val output = requireNotNull(data.getParcelable<Surface>("output"))
        surface = output
        val address = ComputerDetails.AddressTuple(requireNotNull(data.getString(Game.EXTRA_HOST)),
            data.getInt(Game.EXTRA_PORT, NvHTTP.DEFAULT_HTTP_PORT))
        val port = data.getInt(Game.EXTRA_HTTPS_PORT)
        val id = requireNotNull(data.getString(Game.EXTRA_UNIQUEID))
        val name = data.getString(Game.EXTRA_PAIR_NAME).orEmpty()
        val crypto = PlatformBinding.getCryptoProvider(this)
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(
            requireNotNull(data.getByteArray(Game.EXTRA_SERVER_CERT)).inputStream()) as X509Certificate
        val monitors = NvHTTP(address, port, id, name, cert, crypto).getDisplays().displays
        val selected = data.getString(Game.EXTRA_DISPLAY_NAME)
        val main = monitors.singleOrNull {
            if (selected.isNullOrBlank()) it.isPrimary
            else selected == it.guid || selected == it.name || selected == it.displayName
        }
        val side = monitors.firstOrNull { main != null && it !== main &&
            if (it.guid.isNotBlank()) it.guid != main.guid
            else it.displayName.isNotBlank() && it.displayName != main.displayName }
            ?: return fail(reply, -2)
        val appId = data.getInt("appId")
        val instance = data.getLong("instance")
        require(instance > 0 && appId > 0)
        val config = StreamConfiguration.Builder().setApp(NvApp("XR", appId, false))
            .setResolution(1280, 720).setRefreshRate(24).setLaunchRefreshRate(24)
            .setClientRefreshRateX100(2400).setBitrate(3200).setEnableSops(false).build()
        val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        // Reuse the instance-guarded SDR resume branch. It cannot launch or quit an app.
        val stream = NvConnection(this, address, port, id, name, config, crypto, cert,
            display, side.guid.ifEmpty { side.displayName }, sdr8RetryAppId = appId, sdr8RetryInstance = instance)
        connection = stream
        val video = SideDecoder(output) { fail(reply) }
        decoder = video
        stream.start(SilentAudio, video, object : SideEvents() {
            override fun stageFailed(stage: String, portFlags: Int, errorCode: Int) = fail(reply)
            override fun connectionTerminated(errorCode: Int) = fail(reply)
        })
    }

    private fun close() {
        client = null
        pointer(-1, -1, 0)
        connection?.stop()
        connection = null
        decoder = null
        surface?.release()
        surface = null
    }

    override fun onDestroy() {
        handler.post { close(); worker.quitSafely() }
        super.onDestroy()
    }
}

private object SilentAudio : AudioRenderer {
    override fun setup(audioConfiguration: MoonBridge.AudioConfiguration, sampleRate: Int,
        samplesPerFrame: Int, codec: Int, bitrate: Int) = 0
    override fun start() {}
    override fun stop() {}
    override fun playDecodedAudio(audioData: ShortArray) {}
    override fun cleanup() {}
}

private abstract class SideEvents : NvConnectionListener {
    override fun stageStarting(stage: String) {}
    override fun stageComplete(stage: String) {}

    override fun connectionStarted() {}

    override fun connectionStatusUpdate(connectionStatus: Int) {}

    override fun displayMessage(message: String) {}
    override fun displayTransientMessage(message: String) {}

    override fun rumble(controllerNumber: Short, lowFreqMotor: Short, highFreqMotor: Short) {}
    override fun rumbleTriggers(controllerNumber: Short, leftTrigger: Short, rightTrigger: Short) {}
    override fun setAdaptiveTriggers(
        controllerNumber: Short,
        eventFlags: Byte,
        typeLeft: Byte,
        typeRight: Byte,
        left: ByteArray,
        right: ByteArray
    ) {}

    override fun setHdrMode(enabled: Boolean, hdrMetadata: ByteArray?) {}

    override fun setMotionEventState(controllerNumber: Short, motionType: Byte, reportRateHz: Short) {}

    override fun setControllerLED(controllerNumber: Short, r: Byte, g: Byte, b: Byte) {}

    override fun ds5HapticsPcm(frame: Ds5HapticsPcmFrame) {}
    override fun ds5HapticsIr(frame: Ds5HapticsIrFrame) {}
    override fun ds5HapticsIrExtended(frame: Ds5HapticsIrExtendedFrame) {}
    override fun ds5HapticsState(controllerNumber: Short, state: Ds5HapticsState) {}

    override fun onResolutionChanged(width: Int, height: Int) {}

    override fun onCursorUpdate(
        flags: Int,
        shapeId: Int,
        width: Int,
        height: Int,
        hotspotX: Int,
        hotspotY: Int,
        bgraPixels: ByteArray?
    ) {}

    override fun onRemoteTextContext(context: RemoteTextContext) {}

    override fun onHostSessionStateChanged(locked: Boolean) {}
}
