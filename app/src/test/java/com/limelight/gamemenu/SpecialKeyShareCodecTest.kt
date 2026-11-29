package com.limelight.gamemenu

import com.limelight.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpecialKeyShareCodecTest {

    private val items = listOf(
        SpecialKeyShareCodec.ShareItem(
            name = "任务管理器",
            shortLabel = "Ctrl+Shift+Esc",
            keys = listOf("0xA2", "0xA0", "0x1B")
        ),
        SpecialKeyShareCodec.ShareItem(
            name = "显示桌面",
            shortLabel = null,
            keys = listOf("0x5B", "0x44")
        )
    )

    @Test
    fun encodeDecodeRoundTripPreservesItems() {
        val pack = SpecialKeyShareCodec.SharePack(name = "常用 PC 快捷键", items = items)
        val json = SpecialKeyShareCodec.encodeJson(pack)

        val result = SpecialKeyShareCodec.decode(json)
        assertTrue(result is SpecialKeyShareCodec.DecodeResult.Success)
        val decoded = (result as SpecialKeyShareCodec.DecodeResult.Success).pack
        assertEquals("常用 PC 快捷键", decoded.name)
        assertEquals(items.size, decoded.items.size)
        assertEquals(items[0], decoded.items[0])
        assertEquals(items[1], decoded.items[1])
    }

    @Test
    fun qrUriRoundTripPreservesItems() {
        val pack = SpecialKeyShareCodec.SharePack(name = "pack", items = items)
        val uri = SpecialKeyShareCodec.toQrUri(pack)

        assertTrue(uri != null)
        assertTrue(uri!!.startsWith(SpecialKeyShareCodec.URI_PREFIX))
        val result = SpecialKeyShareCodec.decode(uri)
        assertTrue(result is SpecialKeyShareCodec.DecodeResult.Success)
        assertEquals(items, (result as SpecialKeyShareCodec.DecodeResult.Success).pack.items)
    }

    @Test
    fun qrUriRejectsTamperedChecksum() {
        val pack = SpecialKeyShareCodec.SharePack(name = "pack", items = items)
        val uri = SpecialKeyShareCodec.toQrUri(pack)!!
        val tampered = uri.dropLast(1) + if (uri.last() == '0') '1' else '0'

        val result = SpecialKeyShareCodec.decode(tampered)
        assertTrue(result is SpecialKeyShareCodec.DecodeResult.Failure)
        assertEquals(
            R.string.special_key_import_invalid_qr,
            (result as SpecialKeyShareCodec.DecodeResult.Failure).errorMessageRes
        )
    }

    @Test
    fun decodeRejectsWrongTypeAndVersion() {
        val wrongType = "{\"type\":\"other\",\"version\":1,\"name\":\"x\",\"items\":[]}"
        val wrongVersion = "{\"type\":\"mlvp.special-keys\",\"version\":99,\"name\":\"x\",\"items\":[]}"

        assertTrue(SpecialKeyShareCodec.decode(wrongType) is SpecialKeyShareCodec.DecodeResult.Failure)
        assertTrue(SpecialKeyShareCodec.decode(wrongVersion) is SpecialKeyShareCodec.DecodeResult.Failure)
    }

    @Test
    fun decodeRejectsInvalidKeyCode() {
        val json = "{\"type\":\"mlvp.special-keys\",\"version\":1,\"name\":\"x\"," +
            "\"items\":[{\"name\":\"a\",\"keys\":[\"0x99FF\"]}]}"

        val result = SpecialKeyShareCodec.decode(json)
        assertTrue(result is SpecialKeyShareCodec.DecodeResult.Failure)
        assertEquals(
            R.string.special_key_import_invalid_keycode,
            (result as SpecialKeyShareCodec.DecodeResult.Failure).errorMessageRes
        )
    }

    @Test
    fun decodeRejectsNonStringNameField() {
        val json = "{\"type\":\"mlvp.special-keys\",\"version\":1,\"name\":\"x\"," +
            "\"items\":[{\"name\":true,\"keys\":[\"0x41\"]}]}"

        val result = SpecialKeyShareCodec.decode(json)
        assertTrue(result is SpecialKeyShareCodec.DecodeResult.Failure)
        assertEquals(
            R.string.special_key_import_invalid_name,
            (result as SpecialKeyShareCodec.DecodeResult.Failure).errorMessageRes
        )
    }

    @Test
    fun decodeKeepsDuplicateEntriesForImportStrategy() {
        // 去重属于导入策略（合并/更新/副本）的职责，解码必须保留原始数据。
        val json = "{\"type\":\"mlvp.special-keys\",\"version\":1,\"name\":\"x\"," +
            "\"items\":[{\"name\":\"a\",\"keys\":[\"0x41\"]}," +
            "{\"name\":\"a\",\"keys\":[\"0x41\"]}]}"

        val result = SpecialKeyShareCodec.decode(json)
        assertTrue(result is SpecialKeyShareCodec.DecodeResult.Success)
        assertEquals(2, (result as SpecialKeyShareCodec.DecodeResult.Success).pack.items.size)
    }

    @Test
    fun decodeRejectsTooManyKeysPerItem() {
        val codes = (1..9).joinToString(",") { "\"0x0$it\"" }
        val json = "{\"type\":\"mlvp.special-keys\",\"version\":1,\"name\":\"x\"," +
            "\"items\":[{\"name\":\"a\",\"keys\":[$codes]}]}"

        val result = SpecialKeyShareCodec.decode(json)
        assertTrue(result is SpecialKeyShareCodec.DecodeResult.Failure)
        assertEquals(
            R.string.special_key_import_invalid_keys,
            (result as SpecialKeyShareCodec.DecodeResult.Failure).errorMessageRes
        )
    }

    @Test
    fun decodeRejectsEmptyAndMalformedInput() {
        assertTrue(SpecialKeyShareCodec.decode("") is SpecialKeyShareCodec.DecodeResult.Failure)
        assertTrue(SpecialKeyShareCodec.decode("not json") is SpecialKeyShareCodec.DecodeResult.Failure)
    }

    @Test
    fun toQrUriReturnsNullWhenTooLarge() {
        val hugeItems = (1..SpecialKeyShareCodec.MAX_ITEMS).map { index ->
            SpecialKeyShareCodec.ShareItem(
                name = "按键项目名称非常长的条目$index",
                shortLabel = "Ctrl+Shift+Alt+F$index",
                keys = List(SpecialKeyShareCodec.MAX_KEYS_PER_ITEM) { code ->
                    "0x" + (0x30 + code).toString(16)
                }
            )
        }
        val pack = SpecialKeyShareCodec.SharePack(name = "huge", items = hugeItems)

        assertNull(SpecialKeyShareCodec.toQrUri(pack))
    }

    @Test
    fun base64UrlRoundTrip() {
        val bytes = "mlvp 特殊按键 share pack".toByteArray(Charsets.UTF_8)
        val encoded = SpecialKeyShareCodec.Base64Url.encode(bytes)
        val decoded = SpecialKeyShareCodec.Base64Url.decode(encoded)

        assertEquals(bytes.toList(), decoded.toList())
    }
}

