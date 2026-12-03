package com.limelight.computers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QqMailboxAccountTest {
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
