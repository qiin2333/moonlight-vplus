package com.limelight.computers

import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.ComputerDetails.AddressTuple
import java.net.ConnectException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QqMailboxAccountTest {
    private val endpoint = QqMailbox.Endpoint("host", "2001:db8::1", 47989, "", "", "")
    private val lan = AddressTuple("192.168.1.12", 47989)
    private val known = ComputerDetails().apply {
        uuid = endpoint.host
        activeAddress = lan
        localAddress = lan
    }

    @Test
    fun checksOnlyNewRepliesEvenWithGapsInUids() {
        assertEquals(IntRange.EMPTY, QqMailbox.replyWindow(28, true, 29, 29))
        assertEquals(29..29, QqMailbox.replyWindow(29, true, 29, 30))
        assertEquals(26..29, QqMailbox.replyWindow(29, true, 29, 33))
    }

    @Test
    fun boundsReplySearchAfterFolderResetOrMissingUidNext() {
        assertEquals(11..30, QqMailbox.replyWindow(30, false, 100, 31))
        assertEquals(1..3, QqMailbox.replyWindow(3, true, -1, -1))
        assertEquals(IntRange.EMPTY, QqMailbox.replyWindow(0, false, 1, 1))
    }

    @Test
    fun usesKnownLanWhenMailboxIpv6IsUnreachable() {
        val attempts = mutableListOf<AddressTuple>()
        val (address, reply) = endpoint.probeHost(known) {
            attempts.add(it)
            if (it != lan) throw ConnectException()
            "ok"
        }
        assertEquals(listOf(AddressTuple(endpoint.ip, endpoint.port), lan), attempts)
        assertEquals(lan, address)
        assertEquals("ok", reply)
    }

    @Test
    fun noLanRetryForForeignComputerOrCertificateFailure() {
        val attempts = mutableListOf<AddressTuple>()
        val error = runCatching {
            endpoint.probeHost(known) {
                attempts.add(it)
                throw SSLHandshakeException("certificate mismatch")
            }
        }.exceptionOrNull()
        assertEquals(SSLHandshakeException::class.java, error?.javaClass)
        known.uuid = "other"
        runCatching {
            endpoint.probeHost(known) {
                attempts.add(it)
                throw ConnectException()
            }
        }
        val ipv6 = AddressTuple(endpoint.ip, endpoint.port)
        assertEquals(listOf(ipv6, ipv6), attempts)
    }

    @Test
    fun acceptsQqNumbersAndFullAddresses() {
        assertEquals("123456@qq.com", QqMailbox.normalizeAccount("123456"))
        assertEquals("1234567890@qq.com", QqMailbox.normalizeAccount(" 1234567890 "))
        assertEquals("user.alias@qq.com", QqMailbox.normalizeAccount(" User.Alias@QQ.COM "))
    }

    @Test
    fun rejectsShortNumbersAndUnsupportedAddresses() {
        assertNull(QqMailbox.normalizeAccount("12345"))
        assertNull(QqMailbox.normalizeAccount("abc123"))
        assertNull(QqMailbox.normalizeAccount("123456@example.com"))
    }
}
