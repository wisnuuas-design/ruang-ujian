package com.ruangujianv2.vmkazp.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

object GoogleSiteQrFetcher {

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val MAX_HTML_BYTES = 2 * 1024 * 1024
    private const val MAX_IMAGE_BYTES = 5 * 1024 * 1024
    private const val MAX_DECODE_DIMENSION = 1024
    private const val CACHE_FILE_NAME = "iphone_qr_latest.png"

    private val CENY8B_CLASS_BEFORE_SRC = Regex(
        """<img[^>]*class\s*=\s*["'][^"']*CENy8b[^"']*["'][^>]*src\s*=\s*["'](https://[^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val CENY8B_SRC_BEFORE_CLASS = Regex(
        """<img[^>]*src\s*=\s*["'](https://[^"']+)["'][^>]*class\s*=\s*["'][^"']*CENy8b[^"']*["']""",
        RegexOption.IGNORE_CASE
    )
    private val GOOGLE_SITE_IMG_TAG = Regex(
        """<img[^>]+src\s*=\s*["'](https://(?:sites\.google\.com/sitesv-images-rt|lh[0-9a-zA-Z.-]*\.googleusercontent\.com)/[^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val GOOGLE_SITE_RAW_IMAGE_URL = Regex(
        """https://(?:sites\.google\.com/sitesv-images-rt|lh[0-9a-zA-Z.-]*\.googleusercontent\.com)/[^"'<>\s\\]+"""
    )

    suspend fun loadCachedQr(context: Context): Bitmap? = withContext(Dispatchers.IO) {
        val cacheFile = File(context.cacheDir, CACHE_FILE_NAME)
        if (!cacheFile.exists() || cacheFile.length() <= 0L) return@withContext null
        return@withContext try {
            val bytes = cacheFile.readBytes()
            decodeScaledBitmap(bytes)
        } catch (_: Exception) {
            null
        }
    }

    suspend fun fetchLatestQr(context: Context, pageUrl: String): Bitmap? = withContext(Dispatchers.IO) {
        val html = fetchText(pageUrl) ?: return@withContext null
        val imageUrl = extractQrImageUrl(html) ?: return@withContext null
        val imageBytes = fetchBytes(imageUrl, MAX_IMAGE_BYTES) ?: return@withContext null
        val bitmap = decodeScaledBitmap(imageBytes) ?: return@withContext null

        saveCacheSafely(context, imageBytes)
        bitmap
    }

    internal fun extractQrImageUrl(html: String): String? {
        val candidate = CENY8B_CLASS_BEFORE_SRC.find(html)?.groupValues?.getOrNull(1)
            ?: CENY8B_SRC_BEFORE_CLASS.find(html)?.groupValues?.getOrNull(1)
            ?: GOOGLE_SITE_IMG_TAG.find(html)?.groupValues?.getOrNull(1)
            ?: GOOGLE_SITE_RAW_IMAGE_URL.find(html)?.value
        return candidate
            ?.replace("&amp;", "&")
            ?.replace("\\u003d", "=")
            ?.replace("\\u0026", "&")
            ?.trim()
            ?.takeIf { it.startsWith("https://") }
    }

    private fun fetchText(urlString: String): String? {
        val bytes = fetchBytes(urlString, MAX_HTML_BYTES) ?: return null
        return String(bytes, Charsets.UTF_8)
    }

    private fun fetchBytes(urlString: String, maxBytes: Int): ByteArray? {
        var connection: HttpURLConnection? = null
        return try {
            val url = URL(urlString)
            connection = (url.openConnection() as? HttpURLConnection) ?: return null
            connection.apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                useCaches = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Cache-Control", "no-cache, no-store, must-revalidate")
                setRequestProperty("Pragma", "no-cache")
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
                )
            }
            val code = connection.responseCode
            if (code !in 200..299) return null

            connection.inputStream.use { stream ->
                readStreamBounded(stream, maxBytes)
            }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun readStreamBounded(input: InputStream, maxBytes: Int): ByteArray? {
        val buffer = ByteArray(8192)
        val output = ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) return null
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun decodeScaledBitmap(bytes: ByteArray): Bitmap? {
        if (bytes.isEmpty()) return null
        val boundsOpts = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

        var sampleSize = 1
        while (
            boundsOpts.outWidth / sampleSize > MAX_DECODE_DIMENSION ||
            boundsOpts.outHeight / sampleSize > MAX_DECODE_DIMENSION
        ) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
    }

    private fun saveCacheSafely(context: Context, bytes: ByteArray) {
        try {
            val tempFile = File(context.cacheDir, "$CACHE_FILE_NAME.tmp")
            val targetFile = File(context.cacheDir, CACHE_FILE_NAME)
            tempFile.writeBytes(bytes)
            if (targetFile.exists()) {
                targetFile.delete()
            }
            tempFile.renameTo(targetFile)
        } catch (_: Exception) {
        }
    }
}
