package com.huangguo.app

import com.huangguo.app.core.crypto.Base64Codec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.Base64

class Base64CodecTest {
    @Test
    fun `standard base64 round trip matches JDK implementation across all byte lengths`() {
        val samples = listOf(
            ByteArray(0),
            byteArrayOf(0x00),
            byteArrayOf(0xFF.toByte(), 0xEE.toByte()),
            byteArrayOf(0x01, 0x02, 0x03),
            ByteArray(256) { it.toByte() },
            "黄果短剧-Base64-API24-Compat!".toByteArray(Charsets.UTF_8)
        )
        for (sample in samples) {
            val expected = Base64.getEncoder().encodeToString(sample)
            val actual = Base64Codec.encodeStandard(sample)
            assertEquals(expected, actual)
            assertArrayEquals(sample, Base64Codec.decodeStandard(actual))
        }
    }

    @Test
    fun `url-safe unpadded base64 round trip matches JDK implementation`() {
        val samples = listOf(
            ByteArray(0),
            byteArrayOf(0xFB.toByte(), 0xFF.toByte(), 0xFE.toByte(), 0x3E, 0x3F),
            ByteArray(65) { (it * 7 + 3).toByte() },
            ByteArray(256) { it.toByte() }
        )
        for (sample in samples) {
            val expected = Base64.getUrlEncoder().withoutPadding().encodeToString(sample)
            val actual = Base64Codec.encodeUrlNoPadding(sample)
            assertEquals(expected, actual)
            assertArrayEquals(sample, Base64Codec.decodeUrl(actual))
        }
    }

    @Test
    fun `decoder ignores embedded whitespace and rejects illegal characters`() {
        val raw = "Hello, Huangguo!".toByteArray(Charsets.UTF_8)
        val encodedWithLines = Base64Codec.encodeStandard(raw).chunked(4).joinToString("\r\n")
        assertArrayEquals(raw, Base64Codec.decodeStandard(encodedWithLines))

        assertThrows(IllegalArgumentException::class.java) {
            Base64Codec.decodeStandard("!!!not_base64!!!")
        }
        assertThrows(IllegalArgumentException::class.java) {
            Base64Codec.decodeStandard("A")
        }
    }
}
