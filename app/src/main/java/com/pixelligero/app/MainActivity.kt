package com.pixelligero.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private val mainHandler = Handler(Looper.getMainLooper())

    private val siteDirectory by lazy { File(filesDir, "pixel-site") }
    private val stagingDirectory by lazy { File(filesDir, "pixel-site-next") }
    private val backupDirectory by lazy { File(filesDir, "pixel-site-backup") }

    private val siteBaseUrl = "https://raw.githubusercontent.com/limenzapantera-creator/vercel-proyect/main"
    private val manifestUrl = "$siteBaseUrl/offline/manifest.json"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.allowFileAccess = false
        webView.settings.allowContentAccess = false

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler(
                "/site/",
                WebViewAssetLoader.InternalStoragePathHandler(this, siteDirectory)
            )
            .build()

        webView.webViewClient = object : WebViewClientCompat() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ) = assetLoader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val uri = request.url
                if (uri.host == "appassets.androidplatform.net") return false
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                } catch (_: Exception) {
                    true
                }
            }
        }

        setContentView(webView)
        showSavedSiteOrMessage()
        refreshSiteInBackground()
    }

    private fun showSavedSiteOrMessage() {
        if (File(siteDirectory, "index.html").isFile) {
            webView.loadUrl("https://appassets.androidplatform.net/site/index.html")
        } else {
            webView.loadDataWithBaseURL(
                null,
                "<html><meta name='viewport' content='width=device-width, initial-scale=1'>" +
                    "<body style='font-family:sans-serif;background:#090909;color:#eee;padding:24px'>" +
                    "<h2>Pixel Ligero</h2><p>Conectate a internet para descargar la primera versión.</p></body></html>",
                "text/html",
                "UTF-8",
                null
            )
        }
    }

    private fun refreshSiteInBackground() {
        Thread {
            try {
                downloadAndReplaceSite()
                mainHandler.post {
                    webView.loadUrl("https://appassets.androidplatform.net/site/index.html")
                }
            } catch (_: Exception) {
                if (!File(siteDirectory, "index.html").isFile) {
                    mainHandler.post { showSavedSiteOrMessage() }
                }
            }
        }.start()
    }

    private fun downloadAndReplaceSite() {
        stagingDirectory.deleteRecursively()
        stagingDirectory.mkdirs()

        val manifestConnection = (URL(manifestUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 20000
            requestMethod = "GET"
        }

        val manifestText = try {
            require(manifestConnection.responseCode in 200..299) { "Could not download offline manifest" }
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
                URL(siteBaseUrl.trimEnd('/') + "/" + remotePath.trimStart('/'))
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
                    require(connection.responseCode in 200..299) { "Download failed: $remoteUrl" }

                    val finalPath = if (relativePath.endsWith(".img")) {
                        relativePath.removeSuffix(".img") + extensionForMime(connection.contentType)
                    } else {
                        relativePath
                    }

                    val target = File(stagingDirectory, finalPath)
                    target.parentFile?.mkdirs()
                    connection.inputStream.use { input ->
                        target.outputStream().buffered().use { output -> input.copyTo(output) }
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
