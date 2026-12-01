package com.huangguo.app.core.crypto

/**
 * Pure Kotlin RFC 4648 Base64 / Base64URL codec.
 * Safe on Android API 24+ (where java.util.Base64 is unavailable) and pure JVM unit tests.
 */
object Base64Codec {
    private val URL_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray()
    private val STD_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray()

    private val DECODE_TABLE = IntArray(128) { -1 }.apply {
        for (i in STD_ALPHABET.indices) this[STD_ALPHABET[i].code] = i
        this['-'.code] = 62
        this['_'.code] = 63
    }

    fun encodeUrlNoPadding(bytes: ByteArray): String = encode(bytes, URL_ALPHABET, pad = false)

    fun encodeStandard(bytes: ByteArray): String = encode(bytes, STD_ALPHABET, pad = true)

    fun decodeUrl(value: String): ByteArray = decode(value)

    fun decodeStandard(value: String): ByteArray = decode(value)

    private fun encode(bytes: ByteArray, alphabet: CharArray, pad: Boolean): String {
        if (bytes.isEmpty()) return ""
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i++].toInt() and 0xFF
            val hasB1 = i < bytes.size
            val b1 = if (hasB1) bytes[i++].toInt() and 0xFF else 0
            val hasB2 = i < bytes.size
            val b2 = if (hasB2) bytes[i++].toInt() and 0xFF else 0

            val triple = (b0 shl 16) or (b1 shl 8) or b2
            out.append(alphabet[(triple ushr 18) and 0x3F])
            out.append(alphabet[(triple ushr 12) and 0x3F])
            if (hasB1) {
                out.append(alphabet[(triple ushr 6) and 0x3F])
            } else if (pad) {
                out.append('=')
            }
            if (hasB2) {
                out.append(alphabet[triple and 0x3F])
            } else if (pad) {
                out.append('=')
            }
        }
        return out.toString()
    }

    private fun decode(value: String): ByteArray {
        if (value.isEmpty()) return ByteArray(0)
        // Strip whitespace and padding
        val clean = IntArray(value.length)
        var count = 0
        for (idx in value.indices) {
            val ch = value[idx]
            if (ch == '=' || ch == '\n' || ch == '\r' || ch == ' ' || ch == '\t') continue
            val code = ch.code
            val mapped = if (code < 128) DECODE_TABLE[code] else -1
            require(mapped >= 0) { "Illegal Base64 character: '$ch' at index $idx" }
            clean[count++] = mapped
        }
        val remainder = count % 4
        require(remainder != 1) { "Invalid Base64 length: $count" }

        val fullGroups = count / 4
        val outLen = fullGroups * 3 + when (remainder) {
            2 -> 1
            3 -> 2
            else -> 0
        }
        val out = ByteArray(outLen)
        var srcIdx = 0
        var dstIdx = 0
        repeat(fullGroups) {
            val v = (clean[srcIdx] shl 18) or
                (clean[srcIdx + 1] shl 12) or
                (clean[srcIdx + 2] shl 6) or
                clean[srcIdx + 3]
            srcIdx += 4
            out[dstIdx++] = ((v ushr 16) and 0xFF).toByte()
            out[dstIdx++] = ((v ushr 8) and 0xFF).toByte()
            out[dstIdx++] = (v and 0xFF).toByte()
        }
        if (remainder == 2) {
            val v = (clean[srcIdx] shl 18) or (clean[srcIdx + 1] shl 12)
            out[dstIdx] = ((v ushr 16) and 0xFF).toByte()
        } else if (remainder == 3) {
            val v = (clean[srcIdx] shl 18) or (clean[srcIdx + 1] shl 12) or (clean[srcIdx + 2] shl 6)
            out[dstIdx++] = ((v ushr 16) and 0xFF).toByte()
            out[dstIdx] = ((v ushr 8) and 0xFF).toByte()
        }
        return out
    }
}
