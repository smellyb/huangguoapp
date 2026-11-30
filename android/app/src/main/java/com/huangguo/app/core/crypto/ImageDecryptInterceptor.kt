package com.huangguo.app.core.crypto

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Plaintext magic sniffer + AES-128-CBC (NoPadding) decryptor for huangguoai CDN covers.
 * Mirrors `src/services/imageDecryptor.ts` natively without temporary WebView Blob URLs.
 */
object CoverCipher {
    private const val KEY_STR = "f5d965df75336270"
    private const val IV_STR = "97b60394abc2fbe1"

    private val keySpec = SecretKeySpec(KEY_STR.toByteArray(Charsets.UTF_8), "AES")
    private val ivSpec = IvParameterSpec(IV_STR.toByteArray(Charsets.UTF_8))

    fun sniffPlainImageMime(bytes: ByteArray): String {
        if (bytes.size < 12) return ""
        // JPEG
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
            return "image/jpeg"
        }
        // WebP: RIFF....WEBP
        if (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        ) {
            return "image/webp"
        }
        // PNG: 89 P N G 0D 0A 1A 0A
        if (bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'N'.code.toByte() && bytes[3] == 'G'.code.toByte() &&
            bytes[4] == 0x0D.toByte() && bytes[5] == 0x0A.toByte() &&
            bytes[6] == 0x1A.toByte() && bytes[7] == 0x0A.toByte()
        ) {
            return "image/png"
        }
        // GIF87a / GIF89a
        if (bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == '8'.code.toByte() &&
            (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
            bytes[5] == 'a'.code.toByte()
        ) {
            return "image/gif"
        }
        return ""
    }

    fun decryptIfNeeded(rawBytes: ByteArray): ByteArray {
        if (rawBytes.isEmpty()) return rawBytes
        if (rawBytes[0] == '<'.code.toByte()) {
            throw IllegalStateException("Invalid image binary received (HTML payload)")
        }
        if (sniffPlainImageMime(rawBytes).isNotEmpty()) {
            return rawBytes
        }
        require(rawBytes.size >= 16) { "Encrypted image payload too short: ${rawBytes.size}" }

        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec)

        return if (rawBytes.size % 16 == 0) {
            cipher.doFinal(rawBytes)
        } else {
            val alignedLen = (rawBytes.size + 15) and 15.inv()
            val padded = rawBytes.copyOf(alignedLen)
            cipher.doFinal(padded).copyOf(rawBytes.size)
        }
    }

    fun mimeFromUrl(url: String): String {
        val clean = url.substringBefore('?').substringBefore('#')
        return when (clean.substringAfterLast('.', "").lowercase()) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "avif" -> "image/avif"
            else -> "image/jpeg"
        }
    }
}

class ImageDecryptInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        if (!response.isSuccessful) return response

        val body = response.body ?: return response
        val contentType = response.header("Content-Type").orEmpty()
        if (contentType.contains("text/html", ignoreCase = true) ||
            contentType.contains("image/svg", ignoreCase = true)
        ) {
            return response
        }

        val url = request.url.toString()
        val bytes = body.bytes()
        if (bytes.isEmpty()) return response

        val plainBytes = CoverCipher.decryptIfNeeded(bytes)
        val detectedMime = CoverCipher.sniffPlainImageMime(plainBytes)
            .ifEmpty { CoverCipher.mimeFromUrl(url) }
        return response.newBuilder()
            .body(plainBytes.toResponseBody(detectedMime.toMediaTypeOrNull()))
            .build()
    }
}
