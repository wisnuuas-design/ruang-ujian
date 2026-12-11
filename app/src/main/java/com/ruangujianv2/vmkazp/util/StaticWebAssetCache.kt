package com.ruangujianv2.vmkazp.util

import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

object StaticWebAssetCache {

    private const val CACHE_DIR_NAME = "static_web_cache"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_ASSET_BYTES = 10 * 1024 * 1024

    // Matches immutable content-hashed Vite/Webpack assets (e.g. /assets/index-DIgLeouy.js) or static fonts.
    private val HASHED_ASSET_PATH_REGEX = Regex(
        """/assets/[^/]+-[A-Za-z0-9_-]{6,}\.(js|mjs|css|woff2?|ttf|png|jpg|jpeg|webp|svg)$""",
        RegexOption.IGNORE_CASE
    )
    private val FONT_ASSET_REGEX = Regex(
        """\.(woff2?|ttf|otf)$""",
        RegexOption.IGNORE_CASE
    )

    fun interceptIfEligible(context: Context, request: WebResourceRequest?): WebResourceResponse? {
        if (request == null) return null
        if (!request.method.equals("GET", ignoreCase = true)) return null

        val uri = request.url ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null

        val urlString = uri.toString()
        val path = uri.path.orEmpty()
        val host = uri.host.orEmpty().lowercase()

        if (path.contains("/api/", ignoreCase = true)) return null

        val isImmutableAsset = HASHED_ASSET_PATH_REGEX.containsMatchIn(path) ||
            (host == "fonts.gstatic.com" && FONT_ASSET_REGEX.containsMatchIn(path))
        if (!isImmutableAsset) return null

        val mimeType = resolveMimeType(path) ?: return null
        val encoding = if (isTextMime(mimeType)) "UTF-8" else null

        val cacheDir = File(context.applicationContext.cacheDir, CACHE_DIR_NAME)
        val cacheFile = File(cacheDir, sha256Hex(urlString))

        if (cacheFile.exists() && cacheFile.length() > 0L) {
            return try {
                buildResponse(mimeType, encoding, cacheFile.inputStream())
            } catch (_: Exception) {
                null
            }
        }

        val downloaded = downloadAssetBytes(urlString) ?: return null
        saveCacheFileSafely(cacheDir, cacheFile, downloaded)
        return buildResponse(mimeType, encoding, ByteArrayInputStream(downloaded))
    }

    private fun buildResponse(
        mimeType: String,
        encoding: String?,
        stream: java.io.InputStream
    ): WebResourceResponse {
        val headers = mapOf(
            "Access-Control-Allow-Origin" to "*",
            "Cache-Control" to "public, max-age=31536000, immutable"
        )
        return WebResourceResponse(
            mimeType,
            encoding,
            200,
            "OK",
            headers,
            stream
        )
    }

    private fun downloadAssetBytes(urlString: String): ByteArray? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(urlString).openConnection() as? HttpURLConnection) ?: return null
            connection.apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
            }
            if (connection.responseCode !in 200..299) return null

            connection.inputStream.use { input ->
                val buffer = ByteArray(16_384)
                val out = ByteArrayOutputStream()
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    total += read
                    if (total > MAX_ASSET_BYTES) return null
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun saveCacheFileSafely(cacheDir: File, target: File, bytes: ByteArray) {
        try {
            if (!cacheDir.exists()) {
                cacheDir.mkdirs()
            }
            val tmp = File(cacheDir, "${target.name}.tmp")
            tmp.writeBytes(bytes)
            if (target.exists()) {
                target.delete()
            }
            tmp.renameTo(target)
        } catch (_: Exception) {
        }
    }

    private fun resolveMimeType(path: String): String? {
        val lower = path.lowercase()
        return when {
            lower.endsWith(".js") || lower.endsWith(".mjs") -> "application/javascript"
            lower.endsWith(".css") -> "text/css"
            lower.endsWith(".woff2") -> "font/woff2"
            lower.endsWith(".woff") -> "font/woff"
            lower.endsWith(".ttf") -> "font/ttf"
            lower.endsWith(".otf") -> "font/otf"
            lower.endsWith(".svg") -> "image/svg+xml"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            else -> null
        }
    }

    private fun isTextMime(mime: String): Boolean {
        return mime == "application/javascript" || mime == "text/css" || mime == "image/svg+xml"
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }
}
