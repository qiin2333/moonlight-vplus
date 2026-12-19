package com.limelight.nvstream.wol

import android.content.Context
import com.limelight.nvstream.http.ComputerDetails

// Keep overrides local and separate from server updates so reset uses the latest reported MAC.
internal object WolMacStore {
    private fun preferences(context: Context) =
        context.getSharedPreferences("wol_mac_overrides", Context.MODE_PRIVATE)

    fun manual(context: Context, uuid: String): String? =
        preferences(context).getString(uuid, null)

    fun resolve(context: Context, computer: ComputerDetails): String? =
        WolMac.resolve(computer.uuid?.let { manual(context, it) }, computer.macAddress)

    fun set(context: Context, uuid: String, address: String?) {
        preferences(context).edit().putString(uuid, address).apply()
    }
}
