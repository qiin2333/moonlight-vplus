package com.limelight.xr.ui

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.HorizontalScrollView
import android.widget.TextView
import java.util.ArrayDeque
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/** Touch and sensor samples are consumed on the same thread as the spatial controls. */
internal class PhonePreview(
    private val owner: Activity,
    private val available: () -> Unit,
    private val lost: () -> Unit
) : TextureView.SurfaceTextureListener, SensorEventListener {
    private val sensors = owner.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyro = sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val zh = owner.resources.configuration.locales[0].language == "zh"
    private val canvas = TextureView(owner)
    private val lock = Any()
    private val sample = FloatArray(9)
    private class Contact(val x: Float, val y: Float, val button: Int)
    private val contacts = ArrayDeque<Contact>()
    private var yaw = 0f
    private var pitch = 0f
    private var menu = false
    private var center = false
    private var eye = 0
    private var hz = 60f
    private var lastNs = 0L
    private var motion = false
    private var looking = false
    private var lookButton: TextView? = null
    private var secondary = false
    private var finger = -1
    private var lastX = 0f
    private var lastY = 0f
    private var active = false
    private val tick = Semaphore(0)
    private val vsync = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!active) return
            if (tick.availablePermits() == 0) tick.release()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }
    // TextureView can discard queued frames. Never build a backlog of display ticks.
    fun awaitFrame() { tick.tryAcquire(60, TimeUnit.MILLISECONDS) }

    var output: Surface? = null
        private set

    private fun t(cn: String, en: String) = if (zh) cn else en
    private fun dp(value: Int) = (owner.resources.displayMetrics.density * value).roundToInt()

    private fun style(button: TextView, selected: Boolean) {
        button.setTextColor(if (selected) 0xffff8fa3.toInt() else 0xfff7f3f7.toInt())
        button.background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(if (selected) 0xed593240.toInt() else 0xe61c1d22.toInt())
            setStroke(dp(1), if (selected) 0xffff8fa3.toInt() else 0x42ffffff)
        }
    }

    fun attach() {
        val host = FrameLayout(owner)
        host.setBackgroundColor(Color.BLACK)
        canvas.surfaceTextureListener = this
        canvas.setOnTouchListener { view, event -> touch(view, event) }
        host.addView(canvas, FrameLayout.LayoutParams(-1, -1))
        val rail = LinearLayout(owner)
        val scroller = HorizontalScrollView(owner).apply { isHorizontalScrollBarEnabled = false; addView(rail) }
        fun button(title: String, click: (TextView) -> Unit) {
            val b = TextView(owner)
            b.text = title
            b.gravity = Gravity.CENTER
            b.textSize = 13f
            b.setPadding(dp(11),0,dp(11),0)
            style(b,false)
            b.setOnClickListener { click(b) }
            rail.addView(b, LinearLayout.LayoutParams(-2,dp(40)).apply { marginStart = dp(5) })
        }
        button(t("菜单","Menu")) { toggleMenu() }
        button(t("回正","Center")) { reset() }
        if (gyro != null) button(t("体感","Gyro")) {
            motion = !motion
            reset()
            listen()
            style(it,motion)
        }
        button(t("转头","Look")) {
            lookButton = it
            cancel()
            looking = !looking
            style(it,looking)
        }
        button(t("右键","Right click")) {
            cancel()
            secondary = !secondary
            style(it,secondary)
        }
        val modes = arrayOf(t("双眼","Both eyes"), t("左眼","Left eye"), t("右眼","Right eye"))
        button(modes[0]) {
            cancel()
            synchronized(lock) { eye = (eye + 1) % modes.size }
            it.text = modes[eye]
            style(it,eye != 0)
        }
        host.addView(scroller, FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(5)
        })
        owner.addContentView(host, ViewGroup.LayoutParams(-1,-1))
    }

    private fun cancel() = synchronized(lock) {
        finger = -1
        contacts.clear()
        contacts.add(Contact(0f,0f,-1))
    }

    private fun stopLooking() {
        looking = false
        lookButton?.let { style(it,false) }
    }

    fun toggleMenu() = synchronized(lock) {
        // Restore the touch ray when coming back from drag-to-look.
        stopLooking()
        cancel()
        menu = true
    }

    private fun reset() = synchronized(lock) {
        stopLooking()
        cancel()
        yaw = 0f
        pitch = 0f
        center = true
    }

    private fun touch(view: View, e: MotionEvent): Boolean = synchronized(lock) {
        if (!active) return true
        if (e.actionMasked == MotionEvent.ACTION_CANCEL || e.pointerCount != 1) {
            cancel()
            return true
        }
        val x = e.x / view.width.coerceAtLeast(1)
        val y = e.y / view.height.coerceAtLeast(1)
        val down = e.actionMasked == MotionEvent.ACTION_DOWN
        val up = e.actionMasked == MotionEvent.ACTION_UP
        if (down) finger = e.getPointerId(0)
        if (finger != e.getPointerId(0)) return true
        if (looking) {
            if (!down) {
                yaw -= (x-lastX)*2.4f
                pitch = (pitch-(y-lastY)*1.5f).coerceIn(-1.35f,1.35f)
            }
            lastX = x
            lastY = y
        } else {
            // Preserve quick down/up pairs even when both occur between render frames.
            if (contacts.size >= 24) {
                cancel()
                return true
            }
            if (!up && !down && contacts.peekLast()?.button in 1..2 && contacts.size > 1) contacts.removeLast()
            contacts.add(Contact(x,y,if (up) 3 else if (secondary) 2 else 1))
        }
        if (up) finger = -1
        true
    }

    // The returned array is only written by the render thread.
    fun poll(): FloatArray = synchronized(lock) {
        val point = contacts.pollFirst()
        if (point != null) {
            sample[0] = point.x
            sample[1] = point.y
            sample[6] = point.button.toFloat()
        } else if (sample[6] != 1f && sample[6] != 2f) sample[6] = 0f
        sample[2] = yaw
        sample[3] = pitch
        sample[4] = if (menu) 1f else 0f
        sample[5] = if (center) 1f else 0f
        sample[7] = eye.toFloat()
        sample[8] = hz
        menu = false
        center = false
        sample
    }

    fun resume(enabled: Boolean) {
        active = enabled
        Choreographer.getInstance().removeFrameCallback(vsync)
        if (active) Choreographer.getInstance().postFrameCallback(vsync)
        else {
            tick.drainPermits()
            cancel()
        }
        listen()
    }

    private fun listen() {
        sensors.unregisterListener(this)
        lastNs = 0
        if (active && motion && gyro != null) sensors.registerListener(this, gyro, SensorManager.SENSOR_DELAY_GAME)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val dt = (event.timestamp - lastNs) * 1e-9f
        lastNs = event.timestamp
        if (!motion || !active || dt !in 0f..0.1f) return
        val x = event.values[0]
        val y = event.values[1]
        val (horizontal, vertical) = when (canvas.display?.rotation) {
            Surface.ROTATION_90 -> y to -x
            Surface.ROTATION_270 -> -y to x
            Surface.ROTATION_180 -> -x to -y
            else -> x to y
        }
        synchronized(lock) {
            if (abs(vertical) > .014f) yaw += vertical * dt
            if (abs(horizontal) > .014f) pitch = (pitch+horizontal*dt).coerceIn(-1.35f,1.35f)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        output = Surface(texture)
        synchronized(lock) { hz = canvas.display?.refreshRate ?: 60f }
        available()
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        resume(false)
        lost()
        output?.release()
        output = null
        return true
    }
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture,width: Int,height: Int) = Unit
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
}
