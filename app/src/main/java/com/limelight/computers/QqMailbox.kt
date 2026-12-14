package com.limelight.computers

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.limelight.LimeLog
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.ComputerDetails.AddressTuple
import com.limelight.utils.NetHelper
import kotlinx.coroutines.delay
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.Properties
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.mail.Folder
import javax.mail.AuthenticationFailedException
import javax.mail.MessagingException
import javax.mail.UIDFolder
import javax.mail.Session
import javax.mail.Store
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage

class QqMailbox(private val context: Context) {
    data class Account(val email: String, val authorization: String)
    data class Endpoint(val host: String, val ip: String, val port: Int, val ticket: String, val pin: String, val name: String) {
        // Only probe server info here. A pairing ticket is single-use.
        internal fun <T> probeHost(known: ComputerDetails?, probe: (AddressTuple) -> T): Pair<AddressTuple, T> {
            val addresses = linkedSetOf(AddressTuple(ip, port))
            if (known?.uuid == host) {
                val candidates = listOfNotNull(known.activeAddress, known.localAddress, known.manualAddress) +
                    known.knownRoutes().map { it.endpoint.asTuple() }
                candidates.filterTo(addresses) {
                    isLanIpv4Address(it) && it.port in 6..65535
                }
            }
            for (address in addresses) {
                try {
                    return address to probe(address)
                } catch (e: IOException) {
                    if (e !is SocketException && e !is SocketTimeoutException) throw e
                }
            }
            throw IOException("邮箱已验证，但无法连接电脑。请检查局域网连接或 IPv6 网络。")
        }
    }
    private val prefs = context.getSharedPreferences("qq-mailbox-v2", Context.MODE_PRIVATE)
    val savedHost get() = prefs.getString("host", null)
    private fun hostPrefs(host: String) = context.getSharedPreferences("qq-mailbox-host-$host", Context.MODE_PRIVATE)
    private fun records(host: String?) = if (host == null || host == savedHost && !hostPrefs(host).contains("ip")) prefs else hostPrefs(host)
    fun emailFor(host: String?) = host?.let { records(it).getString("email", null) }
    private val alias = "moonlight-mailbox-v2"
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun saved(host: String? = null): Account? {
        val prefs = records(host)
        if (Build.VERSION.SDK_INT < 23) return null
        val email = prefs.getString("email", null) ?: return null
        return runCatching {
            val bytes = Base64.decode(prefs.getString("credential", ""), Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            cipher.updateAAD(email.toByteArray())
            Account(email, cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8))
        }.getOrNull()
    }
    fun cachedAddress(host: String, legacyPort: Int?): ComputerDetails.AddressTuple? {
        val prefs = records(host)
        val ip = prefs.getString("ip", null) ?: return null
        val port = prefs.getInt("port", legacyPort ?: 0)
        if (port !in 6..65535) return null
        return ComputerDetails.AddressTuple(ip, port)
    }
    fun remember(account: Account, endpoint: Endpoint) {
        val edit = hostPrefs(endpoint.host).edit()
            .putString("host", endpoint.host)
            .putString("ip", endpoint.ip)
            .putInt("port", endpoint.port)
        if (Build.VERSION.SDK_INT >= 23) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.updateAAD(account.email.toByteArray())
            edit.putString("email",account.email).putString("credential", Base64.encodeToString(
                cipher.iv + cipher.doFinal(account.authorization.toByteArray()), Base64.NO_WRAP))
        }
        edit.apply()
    }
    suspend fun resolve(
        account: Account,
        pem: ByteArray,
        target: String?,
        onHostsFound: (List<Endpoint>) -> Unit
    ): List<Endpoint> {
        val cached = if (target != null) records(target).getString("ip","-") ?: "-" else "-"
        return exchange(account, pem, target, cached, onHostsFound)
    }

    companion object {
        internal fun isLanIpv4Address(address: AddressTuple): Boolean =
            ':' !in address.address && !address.address.startsWith("127.") &&
                NetHelper.isIpLiteral(address.address) && NetHelper.isLanAddress(address.address)

        internal fun replyWindow(count: Int, sameFolder: Boolean, first: Long, next: Long): IntRange {
            val limit = when {
                !sameFolder || first <= 0 || next <= 0 -> 20
                next <= first -> 0
                else -> minOf(20L, next - first).toInt()
            }
            return maxOf(1, count - limit + 1)..count
        }

        private val random = SecureRandom()
        private val qqNumber = Regex("[0-9]{6,64}")
        private val qqAddress = Regex("[a-z0-9._+\\-]{1,64}@qq\\.com")

        fun normalizeAccount(input: String): String? {
            val account = input.trim().lowercase(Locale.ROOT)
            return when {
                qqNumber.matches(account) -> "$account@qq.com"
                qqAddress.matches(account) -> account
                else -> null
            }
        }
        private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
        private fun randomHex(count: Int) = hex(ByteArray(count).also(random::nextBytes))
        private fun message(session: Session, account: Account, title: String, body: String) =
            MimeMessage(session).apply {
                val owner = InternetAddress(account.email, true)
                setFrom(owner)
                setRecipient(javax.mail.Message.RecipientType.TO, owner)
                subject = title
                setText(body, "us-ascii")
                saveChanges()
            }
        private fun folder(store: Store, name: String) = store.getFolder(name).also {
            if (!it.exists() && !it.create(Folder.HOLDS_MESSAGES) && !it.exists()) throw IOException("无法创建串流邮件夹")
        }
        private suspend fun exchange(
            account: Account,
            pem: ByteArray,
            target: String?,
            cached: String,
            onHostsFound: (List<Endpoint>) -> Unit
        ): List<Endpoint> {
            require(account.email.matches(Regex("[A-Za-z0-9._+\\-]{1,64}@qq\\.com")))
            require(account.authorization.matches(Regex("[A-Za-z0-9]{16}")))
            val session = Session.getInstance(Properties().apply {
                for (p in listOf("imaps","smtps")) {
                    setProperty("mail.$p.ssl.checkserveridentity","true")
                    setProperty("mail.$p.connectiontimeout","10000")
                    setProperty("mail.$p.timeout","12000")
                    setProperty("mail.$p.writetimeout","12000")
                }
                setProperty("mail.smtps.auth","true")
                setProperty("mail.smtps.auth.mechanisms","LOGIN")
                setProperty("mail.imaps.peek","true")
                setProperty("mail.imaps.timeout","6000")
            })
            val rid = randomHex(16)
            val secret = randomHex(32)
            val stamp = System.currentTimeMillis()/1000
            val fingerprint = hex(MessageDigest.getInstance("SHA-256").digest(pem))
            session.getStore("imaps").use { store ->
                store.connect("imap.qq.com", 993, account.email, account.authorization)
                LimeLog.info("QQ 邮箱：IMAP 已登录")
                val outgoing = folder(store,"Sunshine-Link-Requests")
                val replies = "Sunshine-Link-Replies"
                val incoming = folder(store, replies)
                // Snapshot the reply folder before submitting this request, so older
                // messages do not require a separate network round trip on every poll.
                incoming.open(Folder.READ_ONLY)
                val originalValidity = (incoming as UIDFolder).uidValidity
                val firstReply = (incoming as UIDFolder).uidNext
                incoming.close(false)
                session.getTransport("smtps").use { smtp ->
                    smtp.connect("smtp.qq.com",465,account.email,account.authorization)
                    val notice = message(session,account,"Moonlight link request $rid","Cached IPv6: $cached")
                    smtp.sendMessage(notice,notice.allRecipients)
                }
                LimeLog.info("QQ 邮箱：SMTP 请求通知已发送")
                outgoing.appendMessages(arrayOf(message(session,account,"Moonlight link request $rid",
                    "Q1 $stamp $rid $secret $fingerprint $cached "+(target ?: "-"))))
                LimeLog.info("QQ 邮箱：已提交发现请求，等待 Sunshine 回复")
                val wanted = "Sunshine link reply $rid"
                val found = linkedMapOf<String, Endpoint>()
                val start = android.os.SystemClock.elapsedRealtime()
                // A long-lived IMAP session can keep reporting the same UIDNEXT
                // after another client appends a reply. Refresh the session, not the ticket.
                var refreshAt = start + 10_000L
                repeat(38) {
                    delay(2000)
                    try {
                        if (android.os.SystemClock.elapsedRealtime() >= refreshAt) {
                            runCatching { store.close() }
                            store.connect("imap.qq.com", 993, account.email, account.authorization)
                            refreshAt = android.os.SystemClock.elapsedRealtime() + 10_000L
                            LimeLog.info("QQ 邮箱：已刷新收信连接，继续等待本次请求")
                        }
                        store.getFolder(replies).use readReplies@{ inbox ->
                            inbox.open(Folder.READ_ONLY)
                            val uids = inbox as UIDFolder
                            val window = replyWindow(inbox.messageCount, uids.uidValidity == originalValidity, firstReply, uids.uidNext)
                            if (window.isEmpty()) return@readReplies
                            LimeLog.info("QQ 邮箱：已读取新增回复")
                            for (msg in inbox.getMessages(window.first, window.last).reversed()) {
                                if (msg.subject != wanted || (msg.from?.singleOrNull() as? InternetAddress)?.address != account.email) continue
                                val raw=(msg.content as? String)?.trim() ?: continue
                                val f=raw.split(' ')
                                if (f.size!=7 || f[0]!="R1" || f[1]!=rid || (target!=null && f[2]!=target)) continue
                                val mac=Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret.toByteArray(),"HmacSHA256")) }
                                val signed=hex(mac.doFinal(raw.substringBeforeLast(' ').toByteArray()))
                                if (!MessageDigest.isEqual(signed.toByteArray(), f.last().toByteArray())) continue
                                val ip=if(f[3]=="=") cached else f[3]
                                if (!ip.matches(Regex("[0-9a-fA-F:]{2,45}")) || !ip.contains(':')) continue
                                val addr=InetAddress.getByName(ip)
                                if (addr !is Inet6Address || (addr.address[0].toInt() and 0xe0)!=0x20) continue
                                val port=f[4].toIntOrNull() ?: continue
                                if (port !in 6..65535 || !f[5].matches(Regex("[0-9a-f]{64}"))) continue
                                LimeLog.info("QQ 邮箱：已收到并验证 Sunshine 回复")
                                val encoded = msg.getHeader("X-Sunshine-Host")?.firstOrNull().orEmpty()
                                val name = if (encoded.matches(Regex("(?:[0-9A-Fa-f]{2}){1,255}"))) encoded.chunked(2).map { it.toInt(16).toByte() }.toByteArray().toString(Charsets.UTF_8).filterNot { it.isISOControl() } else ""
                                val endpoint = Endpoint(f[2],ip,port,rid,f[5],name)
                                if (found.put(endpoint.host, endpoint) != endpoint) {
                                    onHostsFound(found.values.toList())
                                }
                                if (target != null) return listOf(endpoint)
                            }
                        }
                    } catch (e: MessagingException) {
                        if (e is AuthenticationFailedException || e.cause is javax.net.ssl.SSLHandshakeException) throw e
                        LimeLog.info("QQ 邮箱：收信中断，准备重连（${e.javaClass.simpleName}）")
                        refreshAt = 0L
                    }
                    if (found.isNotEmpty() && android.os.SystemClock.elapsedRealtime() - start >= 14000) return found.values.toList()
                }
            }
            throw IOException("未收到 Sunshine 回复，请检查主机邮箱登录状态和公网 IPv6。")
        }
    }
}
