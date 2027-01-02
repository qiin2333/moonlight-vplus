package com.limelight

import android.app.Activity
import android.content.Context
import java.lang.reflect.Method
import kotlin.math.roundToInt

/**
 * PICO OS can host a fullscreen Android activity inside a separate 2D spatial window.
 * Resolve the optional firmware API once and keep resize state local to this Game.
 */
internal class PicoStreamWindow private constructor(
    private val manager: Any,
    private val getInfo: Method,
    private val resize: Method,
) {
    private var original: Window? = null
    private var requested: Size? = null
    private var failed = false

    internal data class Size(val width: Int, val height: Int) {
        fun fit(min: Size, max: Size): Size? {
            if (width <= 0 || height <= 0 || max.width <= 0 || max.height <= 0) return null
            val lower = maxOf(min.width.toDouble() / width, min.height.toDouble() / height)
            val upper = minOf(max.width.toDouble() / width, max.height.toDouble() / height)
            if (lower > upper) return null
            val scale = 1.0.coerceIn(lower, upper)
            return Size((width * scale).roundToInt(), (height * scale).roundToInt())
        }
    }

    private data class Window(val id: Int, val size: Size, val depth: Int)

    fun fit(activity: Activity, width: Int, height: Int) {
        withWindow(activity) { window, info ->
            val target = Size(width, height).fit(
                Size(info.int("minWidth"), info.int("minHeight")),
                Size(info.int("maxWidth"), info.int("maxHeight")),
            ) ?: return@withWindow
            if (original?.id != window.id) {
                original = window
                requested = null
            }
            // The first decoded frame can repeat the initial size while resize is in flight.
            if (target == requested || target == window.size) return@withWindow
            resize.invoke(manager, window.id, intArrayOf(target.width, target.height, window.depth))
            requested = target
        }
    }

    fun restore(activity: Activity) {
        val before = original ?: return
        withWindow(activity) { window, _ ->
            // Leave a replacement window or a manual resize alone.
            if (before.id == window.id && requested == window.size && before.size != window.size) {
                resize.invoke(manager, window.id, intArrayOf(before.size.width, before.size.height, before.depth))
            }
        }
    }

    private fun Any.int(name: String) = javaClass.getField(name).getInt(this)

    private inline fun withWindow(activity: Activity, block: (Window, Any) -> Unit) {
        if (failed) return
        try {
            val info = getInfo.invoke(manager, activity) ?: return
            if (info.int("containerType") != WINDOW_GROUP || info.int("styleForWindowGroup") != PLANAR) return
            val size = Size(info.int("width"), info.int("height"))
            block(Window(info.int("containerId"), size, info.int("depth")), info)
        } catch (e: Exception) {
            failed = true
            LimeLog.warning("PICO window resize unavailable: $e")
        } catch (e: LinkageError) {
            failed = true
            LimeLog.warning("PICO window API incompatible: $e")
        }
    }

    companion object {
        private const val WINDOW_GROUP = 1
        private const val PLANAR = 1

        fun createIfSupported(): PicoStreamWindow? = try {
            val api = Class.forName("com.spatial.app.SpatialContainerManager")
            val getInfo = api.getMethod("getSpatialContainerInfo", Context::class.java)
            val resize = api.getMethod("resizeSpatialContainer", Int::class.java, IntArray::class.java)
            api.getMethod("getInstance").invoke(null)?.let { PicoStreamWindow(it, getInfo, resize) }
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }
    }
}
