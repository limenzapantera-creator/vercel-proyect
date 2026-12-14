package com.pixelligero.app

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class SiteUpdateWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {
    override fun doWork(): Result {
        return try {
            SiteUpdater.download(applicationContext)
            Result.success()
        } catch (_: Exception) {
            Result.failure()
        }
    }
}

private object SiteUpdater {
    private const val SITE_BASE_URL =
        "https://raw.githubusercontent.com/limenzapantera-creator/vercel-proyect/main"
    private const val MANIFEST_URL = "$SITE_BASE_URL/offline/manifest.json"

    private val lock = Any()

    fun download(context: Context) = synchronized(lock) {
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
            require(manifestConnection.responseCode in 200..299) {
                "Could not download offline manifest"
            }
            manifestConnection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            manifestConnection.disconnect()
        }

        val manifest = JSONObject(manifestText)
        val files = manifest.getJSONArray("files")
        require(files.length() > 0 && files.length() <= 200) { "Invalid offline manifest" }

        val rewrittenImages = linkedMapOf<String, String>()

        for (i in 0 until files.length()) {
            val item = files.getJSONObject(i)
            val relativePath = item.getString("path")
            val remotePath = item.optString("url", "/$relativePath")
            val required = item.optBoolean("required", true)
            require(isSafeRelativePath(relativePath)) { "Invalid file path" }

            val remoteUrl = if (remotePath.startsWith("https://")) {
                URL(remotePath)
            } else {
                URL(SITE_BASE_URL.trimEnd('/') + "/" + remotePath.trimStart('/'))
            }
            require(remoteUrl.protocol == "https") { "Only HTTPS downloads are allowed" }

            try {
                val connection = (remoteUrl.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                    requestMethod = "GET"
                }

                try {
                    require(connection.responseCode in 200..299) {
                        "Download failed: $remoteUrl"
                    }

                    val finalPath = if (relativePath.endsWith(".img")) {
                        relativePath.removeSuffix(".img") +
                            extensionForMime(connection.contentType)
                    } else {
                        relativePath
                    }

                    val target = File(stagingDirectory, finalPath)
                    target.parentFile?.mkdirs()
                    connection.inputStream.use { input ->
                        target.outputStream().buffered().use { output ->
                            input.copyTo(output)
                        }
                    }

                    if (relativePath != "index.html") {
                        rewrittenImages[remoteUrl.toString()] = finalPath
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (error: Exception) {
                if (required) throw error
            }
        }

        val downloadedIndex = File(stagingDirectory, "index.html")
        require(downloadedIndex.isFile) { "index.html was not downloaded" }

        var html = downloadedIndex.readText(Charsets.UTF_8)
        for ((remoteUrl, localPath) in rewrittenImages) {
            html = html.replace(remoteUrl, localPath)
        }
        downloadedIndex.writeText(html, Charsets.UTF_8)

        backupDirectory.deleteRecursively()
        if (siteDirectory.exists() && !siteDirectory.renameTo(backupDirectory)) {
            throw IllegalStateException("Could not preserve the previous offline copy")
        }

        if (!stagingDirectory.renameTo(siteDirectory)) {
            if (backupDirectory.exists()) backupDirectory.renameTo(siteDirectory)
            throw IllegalStateException("Could not activate the new offline copy")
        }

        backupDirectory.deleteRecursively()
    }

    private fun extensionForMime(contentType: String?): String {
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase()
        return when (mime) {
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
