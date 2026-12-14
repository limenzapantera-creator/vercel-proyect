package com.pixelligero.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import androidx.webkit.internal.AssetHelper
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {
    private lateinit var webView: WebView
    private val mainHandler = Handler(Looper.getMainLooper())

    private val siteDirectory by lazy { File(filesDir, "pixel-site") }
    private val stagingDirectory by lazy { File(filesDir, "pixel-site-next") }
    private val backupDirectory by lazy { File(filesDir, "pixel-site-backup") }

    // The site must publish /offline/manifest.json with every file needed offline.
    private val siteBaseUrl = "https://juegos-ligeros.vercel.app"
    private val manifestUrl = "$siteBaseUrl/offline/manifest.json"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.allowFileAccess = false
        webView.settings.allowContentAccess = false

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/site/", WebViewAssetLoader.InternalStoragePathHandler(this, siteDirectory))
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
        val index = File(siteDirectory, "index.html")
        if (index.isFile) {
            webView.loadUrl("https://appassets.androidplatform.net/site/index.html")
        } else {
            webView.loadDataWithBaseURL(
                null,
                "<html><meta name='viewport' content='width=device-width, initial-scale=1'>" +
                    "<body style='font-family:sans-serif;background:#111;color:#eee;padding:24px'>" +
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
                // Keep the previous offline copy if the connection or download fails.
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
            manifestConnection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            manifestConnection.disconnect()
        }

        val manifest = JSONObject(manifestText)
        val files = manifest.getJSONArray("files")
        require(files.length() > 0) { "The offline manifest has no files" }

        for (i in 0 until files.length()) {
            val item = files.getJSONObject(i)
            val relativePath = item.getString("path")
            val remotePath = item.optString("url", "/$relativePath")
            require(isSafeRelativePath(relativePath)) { "Invalid file path" }

            val remoteUrl = if (remotePath.startsWith("https://")) {
                URL(remotePath)
            } else {
                URL(siteBaseUrl.trimEnd('/') + "/" + remotePath.trimStart('/'))
            }
            require(remoteUrl.host == URL(siteBaseUrl).host && remoteUrl.protocol == "https") {
                "Offline files must be hosted on the Pixel Ligero domain"
            }

            val target = File(stagingDirectory, relativePath)
            target.parentFile?.mkdirs()

            val connection = (remoteUrl.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 30000
                requestMethod = "GET"
            }
            try {
                connection.inputStream.use { input ->
                    target.outputStream().buffered().use { output -> input.copyTo(output) }
                }
            } finally {
                connection.disconnect()
            }
        }

        require(File(stagingDirectory, "index.html").isFile) { "index.html was not downloaded" }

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

    private fun isSafeRelativePath(path: String): Boolean {
        if (path.isBlank() || path.startsWith("/") || path.contains('\\')) return false
        return path.split('/').none { it == ".." || it == "." || it.isBlank() }
    }
}
