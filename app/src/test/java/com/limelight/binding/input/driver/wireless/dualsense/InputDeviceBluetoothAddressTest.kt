package com.limelight.binding.input.driver.wireless.dualsense

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InputDeviceBluetoothAddressTest {
    private val sony = 0x054C
    private val dualSense = 0x0CE6

    @Test
    fun descriptorIsAndroidsHashOfTheNumbersAndAddress() {
        // `sha1sum` of ":054c:0ce6:uniqueId:02:00:00:aa:bb:cc", then with "nonce:0001" and
        // "nonce:0002" after it: a DualSense's gamepad, motion sensor and touchpad nodes.
        assertEquals("0134eef63b0f8dbb1621874e12dbeefde4b15013",
            InputDeviceBluetoothAddress.descriptorFor(sony, dualSense, "02:00:00:AA:BB:CC"))
        assertEquals("e297f1a5824f0ed7b963b89694056a2520121ee7",
            InputDeviceBluetoothAddress.descriptorFor(sony, dualSense, "02:00:00:aa:bb:cc", nonce = 1))
        assertEquals("15ed7790b43b56a6f64f54ad384947c45bd644bd",
            InputDeviceBluetoothAddress.descriptorFor(sony, dualSense, "02:00:00:aa:bb:cc", nonce = 2))
    }

    @Test
    fun eachOfTwoControllersIsMatchedToItsOwnAddress() {
        val first = "02:00:00:AA:BB:CC"
        val second = "02:00:00:DD:EE:FF"
        val paired = listOf("00:11:22:33:44:55", first, second)
        for (address in listOf(first, second)) {
            val descriptor = InputDeviceBluetoothAddress.descriptorFor(sony, dualSense, address)
            assertEquals(address, InputDeviceBluetoothAddress.matching(descriptor, sony, dualSense, paired))
        }
        // A sibling node, given a nonce, still names its controller.
        val touchpad = InputDeviceBluetoothAddress.descriptorFor(sony, dualSense, second, nonce = 2)
        assertEquals(second, InputDeviceBluetoothAddress.matching(touchpad, sony, dualSense, paired))
    }

    @Test
    fun noAddressIsMatchedForAnotherDeviceOrNumbers() {
        val paired = listOf("02:00:00:AA:BB:CC")
        val other = InputDeviceBluetoothAddress.descriptorFor(sony, dualSense, "02:00:00:00:00:01")
        assertNull(InputDeviceBluetoothAddress.matching(other, sony, dualSense, paired))
        val edge = InputDeviceBluetoothAddress.descriptorFor(sony, 0x0DF2, paired[0])
        assertNull(InputDeviceBluetoothAddress.matching(edge, sony, dualSense, paired))
        assertNull(InputDeviceBluetoothAddress.matching(edge, sony, 0x0DF2, emptyList()))
    }
}
