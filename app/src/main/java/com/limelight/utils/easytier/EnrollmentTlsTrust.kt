package com.limelight.utils.easytier

import androidx.annotation.Keep
import com.limelight.nvstream.http.LimelightCryptoProvider
import java.net.Socket
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager

/**
 * TLS server authentication for a separately authenticated enrollment invitation.
 *
 * The caller must obtain the SHA-256 of the server leaf certificate's DER encoding
 * from the trusted invitation, never from the connection being authenticated.
 * This component does not authenticate an invitation or implement enrollment.
 */
@Keep
internal object EnrollmentTlsTrust {
    private const val SHA256_BYTES = 32
    private const val CLIENT_ALIAS = "Limelight-RSA"

    @Keep
    internal class ConnectionSecurity internal constructor(
        val context: SSLContext,
        val trustManager: X509TrustManager
    )

    /** Reuses the existing GameStream client identity without exporting its private key. */
    fun clientKeyManager(crypto: LimelightCryptoProvider): X509KeyManager = object : X509KeyManager {
        private fun supported(keyType: String?): Boolean =
            crypto.getClientCertificate().publicKey.algorithm.equals("RSA", ignoreCase = true) &&
                (keyType.equals("RSA", ignoreCase = true) || keyType.equals("RSASSA-PSS", ignoreCase = true))

        override fun chooseClientAlias(keyTypes: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? =
            if (keyTypes?.any(::supported) == true) CLIENT_ALIAS else null

        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
            if (supported(keyType)) arrayOf(CLIENT_ALIAS) else null

        override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
            if (alias == CLIENT_ALIAS) arrayOf(crypto.getClientCertificate()) else null

        override fun getPrivateKey(alias: String?): PrivateKey? =
            if (alias == CLIENT_ALIAS) crypto.getClientPrivateKey() else null

        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
    }

    /**
     * An empty client identity is used by default. A future enrollment transport may
     * supply key managers to prove possession of a client certificate during mTLS.
     */
    fun create(
        trustedLeafDerSha256: ByteArray,
        clientKeyManagers: Array<out KeyManager> = emptyArray()
    ): ConnectionSecurity {
        val pin = trustedLeafDerSha256.copyOf()
        require(pin.size == SHA256_BYTES && pin.any { it != 0.toByte() }) {
            "Invalid trusted enrollment certificate fingerprint"
        }
        val trustManager = PinnedLeafTrustManager(pin)
        val context = SSLContext.getInstance("TLS")
        context.init(clientKeyManagers.copyOf(), arrayOf(trustManager), SecureRandom())
        return ConnectionSecurity(context, trustManager)
    }

    private class PinnedLeafTrustManager(private val trustedLeafDerSha256: ByteArray) : X509TrustManager {
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException("Enrollment trust is for server certificates only")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            if (chain.isNullOrEmpty() || authType.isNullOrBlank()) {
                throw CertificateException("Missing enrollment server certificate")
            }
            val leaf = chain[0]
            leaf.checkValidity()
            val actual = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
            if (!MessageDigest.isEqual(trustedLeafDerSha256, actual)) {
                throw CertificateException("Enrollment server certificate mismatch")
            }
        }
    }
}
