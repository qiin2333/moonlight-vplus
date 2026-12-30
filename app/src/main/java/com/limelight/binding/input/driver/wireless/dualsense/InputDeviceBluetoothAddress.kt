package com.limelight.binding.input.driver.wireless.dualsense

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest
import java.util.Locale

/**
 * Finds the Bluetooth address of a controller's InputDevice without the legacy BLUETOOTH
 * permission, which Android requires before it hands an app an input device's address.
 *
 * Android derives every input device's descriptor from its vendor, product and unique ID
 * (`EventHub::generateDescriptor` in frameworks/native): the SHA-1 of
 * `:vvvv:pppp:uniqueId:<id>`, with `nonce:nnnn` appended when another connected device has
 * the same identity, as a controller's motion sensor and touchpad nodes do. A Bluetooth HID
 * device's unique ID is its address, so hashing each paired device's address the same way
 * and comparing it with the InputDevice's descriptor tells which paired device it is.
 */
internal object InputDeviceBluetoothAddress {
    // Try the three nodes observed on DualSense (gamepad, motion sensor, touchpad).
    // Android itself does not limit the nonce to this range.
    private const val NONCES = 3

    /** The descriptor Android gives an input device of these numbers and this address. */
    fun descriptorFor(vendorId: Int, productId: Int, address: String, nonce: Int = 0): String {
        val raw = buildString {
            append(String.format(Locale.ROOT, ":%04x:%04x:", vendorId, productId))
            append("uniqueId:").append(address.lowercase(Locale.ROOT))
            if (nonce != 0) append(String.format(Locale.ROOT, "nonce:%04x", nonce))
        }
        return MessageDigest.getInstance("SHA-1").digest(raw.toByteArray())
            .joinToString("") { String.format(Locale.ROOT, "%02x", it) }
    }

    /** The one of `addresses` whose device has `descriptor`, if any does. */
    fun matching(descriptor: String, vendorId: Int, productId: Int, addresses: Collection<String>): String? =
        addresses.firstOrNull { address ->
            (0 until NONCES).any { nonce ->
                descriptorFor(vendorId, productId, address, nonce).equals(descriptor, ignoreCase = true)
            }
        }

    /** The addresses of the paired Bluetooth devices, or none without permission to read them. */
    @SuppressLint("MissingPermission")
    fun pairedAddresses(context: Context): List<String> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) return emptyList()
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            ?: return emptyList()
        return runCatching { adapter.bondedDevices.map { it.address } }.getOrDefault(emptyList())
    }
}
