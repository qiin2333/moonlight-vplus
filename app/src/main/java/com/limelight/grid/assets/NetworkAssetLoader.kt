package com.limelight.grid.assets

import android.content.Context
import com.limelight.LimeLog
import com.limelight.binding.PlatformBinding
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.NvHTTP
import com.limelight.utils.ServerHelper
import java.io.IOException
import java.io.InputStream

class NetworkAssetLoader(
    private val context: Context,
    private val uniqueId: String,
    @Volatile internal var sessionComputer: ComputerDetails
) {

    fun getBitmapStream(tuple: CachedAppAssetLoader.LoaderTuple): InputStream? {
        var input: InputStream? = null
        try {
            // Queued loads and retries use the latest route while the cache remains keyed by host and app.
            val session = sessionComputer
            val http = NvHTTP(
                ServerHelper.getCurrentAddressFromComputer(session),
                session.httpsPort, uniqueId, "", session.serverCert,
                PlatformBinding.getCryptoProvider(context)
            )
            input = http.getBoxArt(tuple.app)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt() // Restore interrupt status
        } catch (ignored: IOException) {
        }

        if (input != null) {
            LimeLog.info("Network asset load complete: $tuple")
        } else {
            LimeLog.info("Network asset load failed: $tuple")
        }

        return input
    }
}
