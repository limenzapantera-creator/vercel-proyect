package com.pixelligero.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import java.io.File
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private val siteDirectory by lazy { File(filesDir, "pixel-site") }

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
        scheduleSiteUpdates()
        observeImmediateUpdate()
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

    private fun scheduleSiteUpdates() {
        val workManager = WorkManager.getInstance(applicationContext)
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val immediate = OneTimeWorkRequestBuilder<SiteUpdateWorker>()
            .setConstraints(constraints)
            .build()

        workManager.enqueueUniqueWork(
            IMMEDIATE_UPDATE_WORK,
            ExistingWorkPolicy.KEEP,
            immediate
        )

        // Each app opening restarts the two-hour checking window.
        workManager.cancelAllWorkByTag(SCHEDULED_UPDATE_TAG)
        for (minute in 20..120 step 20) {
            val request = OneTimeWorkRequestBuilder<SiteUpdateWorker>()
                .setInitialDelay(minute.toLong(), TimeUnit.MINUTES)
                .setConstraints(constraints)
                .addTag(SCHEDULED_UPDATE_TAG)
                .build()

            workManager.enqueueUniqueWork(
                "$SCHEDULED_UPDATE_PREFIX-$minute",
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }

    private fun observeImmediateUpdate() {
        WorkManager.getInstance(applicationContext)
            .getWorkInfosForUniqueWorkLiveData(IMMEDIATE_UPDATE_WORK)
            .observe(this) { workInfos ->
                if (workInfos.any { it.state == androidx.work.WorkInfo.State.SUCCEEDED } &&
                    File(siteDirectory, "index.html").isFile
                ) {
                    webView.loadUrl("https://appassets.androidplatform.net/site/index.html")
                }
            }
    }

    companion object {
        private const val IMMEDIATE_UPDATE_WORK = "pixel-site-update-now"
        private const val SCHEDULED_UPDATE_TAG = "pixel-site-update-window"
        private const val SCHEDULED_UPDATE_PREFIX = "pixel-site-update-after-open"
    }
}
