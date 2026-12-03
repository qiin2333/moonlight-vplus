package com.limelight.utils.easytier

import android.content.Context
import com.limelight.binding.PlatformBinding
import com.limelight.nvstream.http.ComputerDetails
import java.net.InetSocketAddress
import javax.net.ssl.SSLSocket

/** A matching private IPv4 prefix alone does not identify the paired LAN. */
internal object LanEnrolledHostRoute {
    sealed interface Result {
        data object NotEnrolled : Result
        data object Remote : Result
        data object Failed : Result
        class VerifiedLan internal constructor(private val lease: LanEnrollmentNetwork.Lease) : Result {
            fun isCurrent(): Boolean = try { lease.requireCurrent(); true } catch (_: Exception) { false }
        }
    }

    /** Call from a worker. Pending and imported records never create a new enrollment. */
    fun decide(context: Context, host: ComputerDetails): Result {
        val uuid = host.uuid ?: return Result.NotEnrolled
        val certificate = host.serverCert ?: return Result.NotEnrolled
        val crypto = try { PlatformBinding.getCryptoProvider(context.applicationContext) } catch (_: Exception) {
            return Result.Failed
        } catch (_: LinkageError) { return Result.Failed }
        val record = try {
            LanEnrollmentStore.read(context.applicationContext, uuid, certificate, crypto.getClientCertificate())
        } catch (_: Exception) { return Result.Failed } catch (_: LinkageError) { return Result.Failed }
        if (record == null) return Result.NotEnrolled
        try {
            if (LanDirectRuntime.shouldAttemptRemote(context.applicationContext, host)) return Result.Remote
        } catch (_: Exception) { return Result.Remote }
        val address = host.activeAddress?.address ?: return Result.Remote
        val port = host.httpsPort
        if (port !in 1..65535) return Result.Remote
        return try {
            val lease = LanEnrollmentNetwork.acquire(context.applicationContext, address)
            val pin = LanEnrollmentProof.decodeHex(record.hostCertificateSha256)
            try {
                val tls = EnrollmentTlsTrust.create(pin, arrayOf(EnrollmentTlsTrust.clientKeyManager(crypto)))
                lease.network.socketFactory.createSocket().use { socket ->
                    socket.connect(InetSocketAddress(address, port), 1500)
                    socket.soTimeout = 1500
                    (tls.context.socketFactory.createSocket(socket, address, port, true) as SSLSocket).use {
                        it.startHandshake()
                    }
                }
                lease.requireCurrent()
                Result.VerifiedLan(lease)
            } finally { pin.fill(0) }
        } catch (_: Exception) { Result.Remote } catch (_: LinkageError) { Result.Failed }
    }
}
