package com.limelight.utils.easytier

import android.content.Intent
import androidx.lifecycle.ViewModel

/** One owner per logical Activity. Android retains it across Activity recreation. */
internal class LanDirectActivityRoute : ViewModel() {
    var use: LanDirectRuntime.Use? = null
        private set

    fun claim(intent: Intent, uuid: String?, address: String?, port: Int) {
        if (use == null) use = LanDirectRuntime.claimLaunch(intent, uuid, address, port)
    }

    fun release() {
        use?.close()
        use = null
    }

    override fun onCleared() = release()
}
