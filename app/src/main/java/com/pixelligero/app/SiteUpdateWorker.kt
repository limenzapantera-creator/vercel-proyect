package com.pixelligero.app

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.io.File
import android.os.StatFs
import java.net.HttpURLConnection
import java.net.URL

class SiteUpdateWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        return try {
            var hasUpdate = false
            val updated = SiteUpdater.download(applicationContext) { percent, current, total ->
                if (percent < 0) hasUpdate = true
                else setProgressAsync(androidx.work.workDataOf(
                    "percent" to percent,
                    "currentFile" to current,
                    "totalFiles" to total,
                    "hasUpdate" to hasUpdate
                ))
            }
            Result.success(androidx.work.workDataOf("updated" to updated))
        } catch (_: Exception) {
            Result.failure()
        }
    }
}

private object SiteUpdater {
    private const val SITE_BASE_URL = "https://raw.githubusercontent.com/limenzapantera-creator/vercel-proyect/main"
    private const val MANIFEST_URL = "$SITE_BASE_URL/offline/manifest.json"
    private val lock = Any()

    fun download(context: Context, onProgress: (Int, Int, Int) -> Unit): Boolean = synchronized(lock) {
        val siteDirectory = File(context.filesDir, "pixel-site")
        val stagingDirectory = File(context.filesDir, "pixel-site-next")
        val backupDirectory = File(context.filesDir, "pixel-site-backup")
        stagingDirectory.deleteRecursively()
        stagingDirectory.mkdirs()

        val manifestConnection = (URL(MANIFEST_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 20000
            requestMethod = "GET"
        }
        val manifestText = try {
            require(manifestConnection.responseCode in 200..299) { "No se pudo descargar el manifiesto" }
            manifestConnection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            manifestConnection.disconnect()
        }

        val manifest = JSONObject(manifestText)
        val remoteVersion = manifest.optString("version", "")
        val preferences = context.getSharedPreferences("pixel-site-update", Context.MODE_PRIVATE)
        val availableBytes = StatFs(context.filesDir.absolutePath).availableBytes
        val lowStorageMode = resolveLowStorageMode(availableBytes, preferences)
        val installedVersion = preferences.getString("version", null)
        val previousMode = preferences.getString("download-mode", null)
        val currentMode = if (lowStorageMode) "light" else "full"
        if (installedVersion != null && installedVersion == remoteVersion &&
            previousMode == currentMode && File(siteDirectory, "index.html").isFile) {
            stagingDirectory.deleteRecursively()
            return@synchronized false
        }
        onProgress(-1, 0, 0)
        val files = manifest.getJSONArray("files")
        require(files.length() > 0 && files.length() <= 200) { "Manifiesto no válido" }
        val total = files.length()
        val rewrittenImages = linkedMapOf<String, String>()

        for (i in 0 until total) {
            val item = files.getJSONObject(i)
            val relativePath = item.getString("path")
            val remotePath = item.optString("url", "/$relativePath")
            val required = item.optBoolean("required", true)
            require(isSafeRelativePath(relativePath)) { "Ruta no válida" }

            // In low-storage mode, keep image URLs in the original HTML so WebView
            // loads them from the network instead of storing them inside the app.
            val isImage = relativePath.startsWith("images/") ||
                relativePath.substringAfterLast('.', "").lowercase() in
                setOf("png", "jpg", "jpeg", "webp", "gif", "svg", "avif", "img")
            if (lowStorageMode && isImage) {
                onProgress((((i + 1).toDouble() / total) * 100).toInt().coerceAtMost(99), i + 1, total)
                continue
            }
            val remoteUrl = if (remotePath.startsWith("https://")) URL(remotePath)
                else URL(SITE_BASE_URL.trimEnd('/') + "/" + remotePath.trimStart('/'))
            require(remoteUrl.protocol == "https") { "Solo se permiten descargas HTTPS" }

            try {
                val connection = (remoteUrl.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                    requestMethod = "GET"
                }
                try {
                    require(connection.responseCode in 200..299) { "Falló la descarga: $remoteUrl" }
                    val finalPath = if (relativePath.endsWith(".img"))
                        relativePath.removeSuffix(".img") + extensionForMime(connection.contentType)
                    else relativePath
                    val target = File(stagingDirectory, finalPath)
                    target.parentFile?.mkdirs()

                    connection.inputStream.use { input ->
                        target.outputStream().buffered().use { output ->
                            val buffer = ByteArray(8192)
                            var count: Int
                            var fileBytes = 0L
                            while (input.read(buffer).also { count = it } != -1) {
                                output.write(buffer, 0, count)
                                fileBytes += count
                                val fileFraction = if (connection.contentLengthLong > 0)
                                    (fileBytes.toDouble() / connection.contentLengthLong.toDouble()).coerceIn(0.0, 1.0) else 0.0
                                val percent = (((i + fileFraction) / total) * 100).toInt().coerceIn(0, 99)
                                onProgress(percent, i + 1, total)
                            }
                        }
                    }
                    if (relativePath != "index.html") rewrittenImages[remoteUrl.toString()] = finalPath
                } finally {
                    connection.disconnect()
                }
            } catch (error: Exception) {
                if (required) throw error
            }
            onProgress((((i + 1).toDouble() / total) * 100).toInt().coerceAtMost(99), i + 1, total)
        }

        val downloadedIndex = File(stagingDirectory, "index.html")
        require(downloadedIndex.isFile) { "No se descargó index.html" }
        var html = downloadedIndex.readText(Charsets.UTF_8)
        for ((remoteUrl, localPath) in rewrittenImages) html = html.replace(remoteUrl, localPath)
        downloadedIndex.writeText(html, Charsets.UTF_8)

        backupDirectory.deleteRecursively()
        if (siteDirectory.exists() && !siteDirectory.renameTo(backupDirectory))
            throw IllegalStateException("No se pudo conservar la copia anterior")
        if (!stagingDirectory.renameTo(siteDirectory)) {
            if (backupDirectory.exists()) backupDirectory.renameTo(siteDirectory)
            throw IllegalStateException("No se pudo activar la nueva copia")
        }
        backupDirectory.deleteRecursively()
        preferences.edit().putString("version", remoteVersion).putString("download-mode", currentMode).apply()
        onProgress(100, total, total)
        true
    }

    private fun resolveLowStorageMode(availableBytes: Long, preferences: android.content.SharedPreferences): Boolean {
        val thresholdLow = 200L * 1024L * 1024L
        val thresholdFull = 300L * 1024L * 1024L
        val previousMode = preferences.getString("download-mode", null)
        return when {
            availableBytes < thresholdLow -> true
            availableBytes > thresholdFull -> false
            previousMode == "light" -> true
            previousMode == "full" -> false
            else -> availableBytes < thresholdLow
        }
    }

    private fun extensionForMime(contentType: String?): String {
        return when (contentType?.substringBefore(';')?.trim()?.lowercase()) {
            "image/png" -> ".png"
            "image/webp" -> ".webp"
            "image/gif" -> ".gif"
            "image/svg+xml" -> ".svg"
            "image/avif" -> ".avif"
            else -> ".jpg"
        }
    }

    private fun isSafeRelativePath(path: String): Boolean {
        if (path.isBlank() || path.startsWith("/") || path.contains('\\')) return false
        return path.split('/').none { it == ".." || it == "." || it.isBlank() }
    }
}