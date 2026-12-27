package com.limelight.binding.input.touchpad

import com.limelight.nvstream.NvConnection
import com.limelight.nvstream.jni.MoonBridge

internal object TouchpadFrameSender {
    fun sendFrame(
        conn: NvConnection,
        contacts: List<Contact>,
        widthMm: Short,
        heightMm: Short,
        buttonState: Byte
    ): Int = conn.sendTouchpadFrameEvent(
        contacts.size.toByte(),
        ByteArray(contacts.size) { index -> contacts[index].eventType },
        IntArray(contacts.size) { index -> contacts[index].pointerId },
        FloatArray(contacts.size) { index -> contacts[index].x },
        FloatArray(contacts.size) { index -> contacts[index].y },
        FloatArray(contacts.size) { index -> contacts[index].pressure },
        MoonBridge.LI_ROT_UNKNOWN,
        widthMm,
        heightMm,
        buttonState
    )

    fun sendCancelAll(
        conn: NvConnection,
        widthMm: Short = SCREEN_TOUCHPAD_CANCEL_WIDTH_MM,
        heightMm: Short = SCREEN_TOUCHPAD_CANCEL_HEIGHT_MM
    ): Int = sendFrame(
        conn,
        listOf(Contact(MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, 0, 0f, 0f, 0f)),
        widthMm,
        heightMm,
        0.toByte()
    )

    fun sendLegacyCancelAll(
        conn: NvConnection,
        widthMm: Short = SCREEN_TOUCHPAD_CANCEL_WIDTH_MM,
        heightMm: Short = SCREEN_TOUCHPAD_CANCEL_HEIGHT_MM
    ): Int = conn.sendTouchpadEvent(
        MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL,
        0,
        0f,
        0f,
        0f,
        0f,
        0f,
        MoonBridge.LI_ROT_UNKNOWN,
        widthMm,
        heightMm,
        0.toByte()
    )
}
