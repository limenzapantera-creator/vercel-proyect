package com.pixelligero.app

import androidx.activity.ComponentActivity
import android.os.Bundle
import android.content.Intent
import android.os.Handler
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.graphics.Color
import android.widget.Toast
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.webkit.WebViewAssetLoader
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.webkit.WebViewClientCompat
import java.io.File
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {
    private lateinit var webView: WebView
    private lateinit var loadingPanel: LinearLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var progressTitle: TextView
    private lateinit var progressDetail: TextView
    private lateinit var retryText: TextView
    private lateinit var updateStatusPanel: LinearLayout
    private lateinit var updateStatusText: TextView
    private lateinit var updateStatusBar: ProgressBar
    private val statusHandler = Handler()
    private var successRunnable: Runnable? = null
    private val siteDirectory by lazy { File(filesDir, "pixel-site") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setSupportMultipleWindows(false)
        }

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/site/", WebViewAssetLoader.InternalStoragePathHandler(this, siteDirectory))
            .build()

        webView.webViewClient = object : WebViewClientCompat() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                assetLoader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                return handleNavigation(request.url.toString())
            }

            @Suppress("DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                return handleNavigation(url)
            }
        }

        val root = FrameLayout(this)
        root.addView(webView, FrameLayout.LayoutParams(-1, -1))
        loadingPanel = buildLoadingPanel()
        root.addView(loadingPanel, FrameLayout.LayoutParams(-1, -1))
        updateStatusPanel = buildUpdateStatusPanel()
        val statusParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            setMargins(18, 0, 18, 22)
        }
        root.addView(updateStatusPanel, statusParams)
        setContentView(root)

        showSavedSiteOrMessage()
        observeDownloads()
        scheduleSiteUpdates()
    }

    private fun handleNavigation(url: String): Boolean {
        val uri = android.net.Uri.parse(url)
        val scheme = uri.scheme?.lowercase()
        if (scheme == "https" || scheme == "http") {
            // Mantener los juegos y páginas web dentro de Pixel Ligero.
            return false
        }
        if (scheme == "file" || scheme == "javascript" || scheme == "about") return false
        return try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
            true
        } catch (_: Exception) {
            true
        }
    }

    private fun buildLoadingPanel(): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(30, 30, 30, 30)
            setBackgroundColor(Color.rgb(9, 9, 9))
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 28, 24, 28)
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.rgb(21, 21, 21))
        }
        val title = TextView(this).apply {
            text = "PIXEL LIGERO"
            textSize = 25f
            setTextColor(Color.rgb(240, 68, 68))
            gravity = Gravity.CENTER
        }
        progressTitle = TextView(this).apply {
            text = "Conectando a internet"
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 18, 0, 8)
        }
        progressDetail = TextView(this).apply {
            text = "Preparando la descarga..."
            textSize = 13f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 18)
        }
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(Color.rgb(240, 68, 68))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(48, 48, 48))
        }
        retryText = TextView(this).apply {
            text = "No se pudo descargar. Comprueba tu conexión y vuelve a abrir la app."
            textSize = 13f
            setTextColor(Color.rgb(255, 119, 119))
            gravity = Gravity.CENTER
            setPadding(0, 18, 0, 0)
            visibility = View.GONE
        }
        card.addView(title)
        card.addView(progressTitle)
        card.addView(progressDetail)
        card.addView(progressBar, LinearLayout.LayoutParams(-1, 12))
        card.addView(retryText)
        panel.addView(card, LinearLayout.LayoutParams(-1, -2))
        return panel
    }

    private fun buildUpdateStatusPanel(): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 14, 18, 14)
            setBackgroundColor(Color.rgb(25, 25, 25))
            elevation = 12f
            visibility = View.GONE
        }
        updateStatusText = TextView(this).apply {
            text = "Descargando actualización..."
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
        }
        updateStatusBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(Color.rgb(240, 68, 68))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(70, 70, 70))
        }
        panel.addView(updateStatusText)
        panel.addView(updateStatusBar, LinearLayout.LayoutParams(-1, 10).apply {
            topMargin = 9
        })
        return panel
    }

    private fun showSavedSiteOrMessage() {
        if (File(siteDirectory, "index.html").isFile) {
            webView.loadUrl("https://appassets.androidplatform.net/site/index.html")
            loadingPanel.visibility = View.GONE
        } else {
            loadingPanel.visibility = View.VISIBLE
            progressTitle.text = "Conectando a internet"
            progressDetail.text = "Descargando Pixel Ligero por primera vez..."
            progressBar.progress = 0
        }
    }

    private fun observeDownloads() {
        val workManager = WorkManager.getInstance(applicationContext)
        workManager.getWorkInfosForUniqueWorkLiveData(IMMEDIATE_UPDATE_WORK).observe(this) { infos ->
            handleWorkInfo(infos?.firstOrNull())
        }
        workManager.getWorkInfosByTagLiveData(SCHEDULED_UPDATE_TAG).observe(this) { infos ->
            infos?.firstOrNull { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.FAILED || it.state == WorkInfo.State.SUCCEEDED }
                ?.let { handleWorkInfo(it) }
        }
    }

    private fun handleWorkInfo(info: WorkInfo?) {
        info ?: return
        val updateFound = info.progress.getBoolean("hasUpdate", false)
        when (info.state) {
            WorkInfo.State.RUNNING -> {
                if (updateFound) {
                    successRunnable?.let { statusHandler.removeCallbacks(it) }
                    updateStatusPanel.visibility = View.VISIBLE
                    updateStatusBar.progress = info.progress.getInt("percent", 0)
                    val percent = updateStatusBar.progress
                    updateStatusText.text = "Descargando actualización · $percent%"
                }
                if (!File(siteDirectory, "index.html").isFile) {
                    loadingPanel.visibility = View.VISIBLE
                    val percent = info.progress.getInt("percent", 0)
                    progressBar.progress = percent
                    progressTitle.text = "Descargando Pixel Ligero"
                    val current = info.progress.getInt("currentFile", 0)
                    val total = info.progress.getInt("totalFiles", 0)
                    progressDetail.text = if (total > 0) "Archivo $current de $total · $percent%" else "Preparando archivos..."
                    retryText.visibility = View.GONE
                }
            }
            WorkInfo.State.SUCCEEDED -> {
                val updated = info.outputData.getBoolean("updated", false)
                if (File(siteDirectory, "index.html").isFile) {
                    if (updated) webView.loadUrl("https://appassets.androidplatform.net/site/index.html")
                    loadingPanel.visibility = View.GONE
                }
                if (updated) showUpdateSuccess()
                else if (updateFound) updateStatusPanel.visibility = View.GONE
            }
            WorkInfo.State.FAILED, WorkInfo.State.CANCELLED -> {
                if (!File(siteDirectory, "index.html").isFile) {
                    loadingPanel.visibility = View.VISIBLE
                    progressTitle.text = "No se pudo conectar"
                    progressDetail.text = "La descarga no se completó."
                    retryText.visibility = View.VISIBLE
                }
                if (updateFound) {
                    updateStatusPanel.visibility = View.GONE
                    Toast.makeText(this, "Error: la descarga de la actualización se interrumpió.", Toast.LENGTH_LONG).show()
                }
            }
            else -> Unit
        }
    }

    private fun showUpdateSuccess() {
        successRunnable?.let { statusHandler.removeCallbacks(it) }
        updateStatusPanel.visibility = View.VISIBLE
        updateStatusText.text = "Éxito"
        updateStatusBar.progress = 100
        successRunnable = Runnable {
            updateStatusPanel.visibility = View.GONE
            successRunnable = null
        }
        statusHandler.postDelayed(successRunnable!!, 3000)
    }

    private fun scheduleSiteUpdates() {
        val workManager = WorkManager.getInstance(applicationContext)
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val immediate = OneTimeWorkRequestBuilder<SiteUpdateWorker>().setConstraints(constraints).build()
        workManager.enqueueUniqueWork(IMMEDIATE_UPDATE_WORK, ExistingWorkPolicy.REPLACE, immediate)

        workManager.cancelAllWorkByTag(SCHEDULED_UPDATE_TAG)
        for (minute in 20..120 step 20) {
            val request = OneTimeWorkRequestBuilder<SiteUpdateWorker>()
                .setInitialDelay(minute.toLong(), TimeUnit.MINUTES)
                .setConstraints(constraints)
                .addTag(SCHEDULED_UPDATE_TAG)
                .build()
            workManager.enqueueUniqueWork("$SCHEDULED_UPDATE_PREFIX-$minute", ExistingWorkPolicy.REPLACE, request)
        }
    }

    override fun onDestroy() {
        successRunnable?.let { statusHandler.removeCallbacks(it) }
        super.onDestroy()
    }

    companion object {
        private const val IMMEDIATE_UPDATE_WORK = "pixel-site-update-now"
        private const val SCHEDULED_UPDATE_TAG = "pixel-site-update-window"
        private const val SCHEDULED_UPDATE_PREFIX = "pixel-site-update-after-open"
    }
}