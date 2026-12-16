package com.pixelligero.app

import androidx.activity.ComponentActivity
import android.os.Bundle
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.StatFs
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.widget.Button
import android.graphics.Color
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.webkit.WebViewAssetLoader
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebSettings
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
    private var manualCheck = false
    private var checkStartedAt = 0L
    private var checkFinishPending = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var updateDialog: android.app.Dialog? = null
    private val siteDirectory by lazy { File(filesDir, "pixel-site") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val storagePreferences = getSharedPreferences("pixel-site-update", MODE_PRIVATE)
        val availableBytes = StatFs(filesDir.absolutePath).availableBytes
        val previousDownloadMode = storagePreferences.getString("download-mode", null)
        val lowStorageMode = when {
            availableBytes < 200L * 1024L * 1024L -> true
            availableBytes > 300L * 1024L * 1024L -> false
            else -> previousDownloadMode == "light"
        }

        webView = WebView(this).apply {
            settings.cacheMode = if (lowStorageMode) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.setSupportMultipleWindows(false)
            settings.allowFileAccess = false
            settings.allowContentAccess = false
        }

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/site/", WebViewAssetLoader.InternalStoragePathHandler(this, siteDirectory))
            .build()

        webView.webViewClient = object : WebViewClientCompat() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                assetLoader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                if (uri.host == "appassets.androidplatform.net") return false

                if (uri.host == "play.google.com" && uri.path == "/store/apps/details") {
                    val packageName = uri.getQueryParameter("id")
                    if (!packageName.isNullOrBlank()) {
                        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
                        if (launchIntent != null) {
                            try {
                                startActivity(launchIntent)
                            } catch (_: Exception) {
                                Toast.makeText(this@MainActivity, "No se pudo abrir la aplicación.", Toast.LENGTH_SHORT).show()
                            }
                        } else {
                            try {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName")))
                            } catch (_: Exception) {
                                Toast.makeText(this@MainActivity, "Esta aplicación no está instalada y no se encontró Google Play.", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                    return true
                }
                if (uri.scheme == "market") {
                    val packageName = uri.getQueryParameter("id")
                    val launchIntent = packageName?.let { packageManager.getLaunchIntentForPackage(it) }
                    if (launchIntent != null) startActivity(launchIntent)
                    return true
                }
                return true
            }
        }

        val root = FrameLayout(this)
        root.addView(webView, FrameLayout.LayoutParams(-1, -1))
        loadingPanel = buildLoadingPanel()
        root.addView(loadingPanel, FrameLayout.LayoutParams(-1, -1))
        val updateButton = TextView(this).apply {
            text = "↻"
            textSize = 28f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(35, 35, 35))
            elevation = 10f
            setPadding(0, 0, 0, 3)
            contentDescription = "Buscar actualizaciones"
            setOnClickListener { checkForUpdates() }
        }
        val density = resources.displayMetrics.density
        val statusBarResource = resources.getIdentifier("status_bar_height", "dimen", "android")
        val statusBarHeight = if (statusBarResource > 0) resources.getDimensionPixelSize(statusBarResource) else (24 * density).toInt()
        val updateButtonParams = FrameLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt(), Gravity.TOP or Gravity.END).apply {
            setMargins(0, statusBarHeight + (8 * density).toInt(), (14 * density).toInt(), 0)
        }
        root.addView(updateButton, updateButtonParams)
        setContentView(root)

        showSavedSiteOrMessage()
        observeDownloads()
        scheduleSiteUpdates()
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
        WorkManager.getInstance(applicationContext)
            .getWorkInfosForUniqueWorkLiveData(IMMEDIATE_UPDATE_WORK)
            .observe(this) { infos ->
                val info = infos?.firstOrNull() ?: return@observe
                when (info.state) {
                    WorkInfo.State.RUNNING -> {
                        val updateFound = info.progress.getBoolean("hasUpdate", false)
                        if (manualCheck && updateFound) {
                            updateDialog?.dismiss()
                            updateDialog = null
                        }
                        if ((manualCheck && updateFound) || !File(siteDirectory, "index.html").isFile) loadingPanel.visibility = View.VISIBLE
                        val percent = info.progress.getInt("percent", 0)
                        progressBar.progress = percent
                        progressTitle.text = "Descargando Pixel Ligero"
                        val current = info.progress.getInt("currentFile", 0)
                        val total = info.progress.getInt("totalFiles", 0)
                        progressDetail.text = if (total > 0) "Archivo $current de $total · $percent%" else "Preparando archivos..."
                        retryText.visibility = View.GONE
                    }
                    WorkInfo.State.SUCCEEDED -> {
                        val updated = info.outputData.getBoolean("updated", true)
                        if (File(siteDirectory, "index.html").isFile) {
                            if (updated) webView.loadUrl("https://appassets.androidplatform.net/site/index.html")
                            loadingPanel.visibility = View.GONE
                        }
                        if (manualCheck) finishManualCheck { }
                    }
                    WorkInfo.State.FAILED -> {
                        if (!File(siteDirectory, "index.html").isFile) {
                            progressTitle.text = "No se pudo conectar"
                            progressDetail.text = "La descarga no se completó."
                            retryText.visibility = View.VISIBLE
                        }
                        if (manualCheck) finishManualCheck {
                            android.widget.Toast.makeText(this@MainActivity, "No se pudo comprobar la actualización.", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                    else -> Unit
                }
            }
    }

    private fun finishManualCheck(afterFinish: () -> Unit) {
        if (!manualCheck || checkFinishPending) return
        checkFinishPending = true
        val elapsed = SystemClock.elapsedRealtime() - checkStartedAt
        val remaining = (5000L - elapsed).coerceAtLeast(0L)
        mainHandler.postDelayed({
            manualCheck = false
            checkFinishPending = false
            updateDialog?.dismiss()
            updateDialog = null
            afterFinish()
        }, remaining)
    }

    private fun checkForUpdates() {
        if (manualCheck) return
        manualCheck = true
        checkFinishPending = false
        checkStartedAt = SystemClock.elapsedRealtime()
        webView.evaluateJavascript("(function(){return localStorage.getItem('pixel-ligero-theme')||'light'})()") { rawTheme ->
            val theme = rawTheme?.trim('"') ?: "light"
            val bg = when (theme) {
                "dark" -> Color.rgb(27, 29, 32)
                "classic" -> Color.rgb(21, 21, 21)
                else -> Color.rgb(245, 245, 242)
            }
            val fg = if (theme == "light") Color.rgb(25, 25, 25) else Color.WHITE
            val accent = if (theme == "classic") Color.rgb(240, 68, 68) else if (theme == "dark") Color.LTGRAY else Color.DKGRAY
            val content = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(42, 34, 42, 30)
                setBackgroundColor(bg)
            }
            val title = TextView(this).apply {
                text = "Pixel Ligero"
                textSize = 20f
                setTextColor(accent)
                gravity = Gravity.CENTER
            }
            val detail = TextView(this).apply {
                text = "Buscando actualizaciones..."
                textSize = 14f
                setTextColor(fg)
                gravity = Gravity.CENTER
                setPadding(0, 14, 0, 0)
            }
            content.addView(title)
            content.addView(detail)
            updateDialog = android.app.AlertDialog.Builder(this)
                .setView(content)
                .setCancelable(false)
                .create().also { it.show() }
            val work = OneTimeWorkRequestBuilder<SiteUpdateWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(applicationContext)
                .enqueueUniqueWork(IMMEDIATE_UPDATE_WORK, ExistingWorkPolicy.REPLACE, work)
        }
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

    companion object {
        private const val IMMEDIATE_UPDATE_WORK = "pixel-site-update-now"
        private const val SCHEDULED_UPDATE_TAG = "pixel-site-update-window"
        private const val SCHEDULED_UPDATE_PREFIX = "pixel-site-update-after-open"
    }
}