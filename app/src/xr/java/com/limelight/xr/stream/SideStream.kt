package com.limelight.xr.stream

import android.content.*
import android.graphics.SurfaceTexture
import android.os.*
import android.view.Surface
import com.limelight.Game
import com.limelight.SpatialGame
import java.util.concurrent.atomic.AtomicBoolean

/** One binding per attempt. Stale replies and frame notifications stay on the old object. */
internal class SideStream(private val game: SpatialGame, texture: Int) : ServiceConnection {
    private val source = SurfaceTexture(texture)
    private val surface = Surface(source)
    private val pending = AtomicBoolean()
    private val matrix = FloatArray(16)
    private val main = Handler(Looper.getMainLooper())
    private val reply = Messenger(Handler(main.looper) { error = it.what; true })
    private val request = Bundle()
    private var bound = false
    @Volatile private var remote: Messenger? = null
    @Volatile private var opened = false
    @Volatile private var error = 0
    @Volatile private var closed = false
    private var last = SystemClock.elapsedRealtime()
    private var rate = 0

    init {
        source.setDefaultBufferSize(1280, 720)
        source.setOnFrameAvailableListener({ pending.set(true) }, main)
        main.post {
            if (closed) return@post
            val stream = game.conn
            if (stream == null || stream.startedInstance <= 0 || stream.startedAppId <= 0) {
                error = -3
                return@post
            }
            val intent = game.intent
            request.apply {
                for (key in listOf(Game.EXTRA_HOST, Game.EXTRA_UNIQUEID, Game.EXTRA_PAIR_NAME))
                    putString(key, intent.getStringExtra(key))
                putString(Game.EXTRA_DISPLAY_NAME, stream.displayName())
                putByteArray(Game.EXTRA_SERVER_CERT, intent.getByteArrayExtra(Game.EXTRA_SERVER_CERT))
                for (key in listOf(Game.EXTRA_PORT, Game.EXTRA_HTTPS_PORT))
                    if (intent.hasExtra(key)) putInt(key, intent.getIntExtra(key, 0))
                putLong("instance", stream.startedInstance)
                putInt("appId", stream.startedAppId)
                putParcelable("output", surface)
            }
            bound = runCatching {
                game.bindService(Intent(game, SpatialStreamService::class.java), this, Context.BIND_AUTO_CREATE)
            }.getOrDefault(false)
            if (!bound) error = -1
        }
    }

    private fun send(code: Int, a: Int = 0, b: Int = 0) {
        val target = remote ?: return
        try {
            target.send(Message.obtain(null, code, a, b).also {
                it.replyTo = reply
                if (code == OPEN) it.data = request
            })
        } catch (e: RemoteException) {
            error = -1
        }
    }

    override fun onServiceConnected(name: ComponentName, service: IBinder) {
        if (closed || error != 0) return
        remote = Messenger(service)
        send(OPEN)
        opened = true
    }
    override fun onServiceDisconnected(name: ComponentName) { error = -1 }
    override fun onBindingDied(name: ComponentName) { error = -1 }

    fun pointer(x: Int, y: Int, button: Byte) =
        send(POINTER, (x shl 16) or (y and 65535), button.toInt())

    fun latch(fps: Int): FloatArray? {
        if (SystemClock.elapsedRealtime() - last > 20000) error = -1
        if (error != 0) {
            return floatArrayOf(error.toFloat())
        }
        if (opened && rate != fps) {
            rate = fps
            send(RATE, fps)
        }
        if (!pending.getAndSet(false)) return null
        source.updateTexImage()
        source.getTransformMatrix(matrix)
        last = SystemClock.elapsedRealtime()
        return matrix
    }

    fun close() {
        closed = true
        source.setOnFrameAvailableListener(null)
        source.release()
        main.post {
            send(CLOSE)
            if (bound) game.unbindService(this)
            surface.release()
        }
    }
}
