package com.sirfancyrabbit.musescorepdf

import android.app.Activity
import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var addressBar: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var statusText: TextView

    // Captured MuseScore media tokens are replayed to the injected extension code.
    private val mediaTokens = ConcurrentHashMap<String, String>()
    private val pdfLock = Any()
    private var pdfOutput: OutputStream? = null
    private var pendingPdfUri: Uri? = null
    private var pendingLegacyPdf: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE),
                STORAGE_PERMISSION_REQUEST
            )
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(4))
        }
        val addressRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addressBar = EditText(this).apply {
            hint = "Enter a MuseScore page or web address"
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            setText("https://musescore.com/")
        }
        addressRow.addView(addressBar, LinearLayout.LayoutParams(0, dp(48), 1f))
        val goButton = Button(this).apply { text = "Go" }
        addressRow.addView(goButton, LinearLayout.LayoutParams(dp(64), dp(48)))
        root.addView(addressRow)

        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun control(label: String, action: () -> Unit) {
            controls.addView(Button(this).apply {
                text = label
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(0, dp(44), 1f))
        }
        control("Back") { if (webView.canGoBack()) webView.goBack() }
        control("Forward") { if (webView.canGoForward()) webView.goForward() }
        control("Refresh") { webView.reload() }
        control("Home") { loadUrl("https://musescore.com/") }
        root.addView(controls)

        val downloadPdfButton = Button(this).apply {
            text = "Download Generated PDF"
            setOnClickListener { requestGeneratedPdf() }
        }
        root.addView(downloadPdfButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
        ))

        statusText = TextView(this).apply {
            text = "Open a MuseScore score, then tap Download Generated PDF."
            textSize = 12f
            setPadding(dp(4), dp(2), dp(4), dp(4))
        }
        root.addView(statusText)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        root.addView(progressBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(3)
        ))

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadsImagesAutomatically = true
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            CookieManager.getInstance().setAcceptCookie(true)
            addJavascriptInterface(this@MainActivity, "AndroidBridge")

            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    addressBar.setText(url.orEmpty())
                    progressBar.visibility = View.VISIBLE
                    progressBar.progress = 0
                    statusText.text = "Loading webpage..."
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    addressBar.setText(url.orEmpty())
                    progressBar.visibility = View.GONE
                    if (isMuseScoreHost(Uri.parse(url.orEmpty()).host.orEmpty())) {
                        injectDownloaderBundle()
                    }
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest
                ): WebResourceResponse? {
                    captureMediaToken(request)
                    if (shouldProxyMediaForCors(request.url)) {
                        return proxyMediaRequest(request)
                    }
                    return super.shouldInterceptRequest(view, request)
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressBar.progress = newProgress
                    progressBar.visibility = if (newProgress >= 100) View.GONE else View.VISIBLE
                }
            }
            setDownloadListener(PdfDownloadListener(this@MainActivity) { message ->
                runOnUiThread {
                    statusText.text = message
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                }
            })
        }

        root.addView(webView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        // Android 15+ draws apps behind the system bars, so pad the layout to stay clear of them.
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or
                        WindowInsets.Type.displayCutout() or
                        WindowInsets.Type.ime()
                )
                view.setPadding(
                    dp(8) + bars.left, dp(8) + bars.top,
                    dp(8) + bars.right, dp(4) + bars.bottom
                )
            }
            insets
        }
        setContentView(root)
        goButton.setOnClickListener { loadAddressBar() }
        addressBar.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) { loadAddressBar(); true } else false
        }
        if (savedInstanceState != null) webView.restoreState(savedInstanceState)
        else webView.loadUrl("https://musescore.com/")
    }

    private fun requestGeneratedPdf() {
        if (!isMuseScoreHost(Uri.parse(webView.url.orEmpty()).host.orEmpty())) {
            Toast.makeText(this, "Open a MuseScore score page first.", Toast.LENGTH_LONG).show()
            return
        }
        val script = """
            (function() {
              if (!window.MuseScoreDownloader || !window.MuseScoreDownloader.request) return false;
              window.MuseScoreDownloader.request('downloadSheet').catch(function(error) {
                if (window.AndroidBridge) {
                  window.AndroidBridge.onProgress('PDF generation failed: ' + String(error), false, true);
                }
              });
              return true;
            })();
        """.trimIndent()
        webView.evaluateJavascript(script) { result ->
            if (result == "false") {
                statusText.text = "Downloader is still loading. Refresh the MuseScore page and try again."
                Toast.makeText(this, "Downloader is not ready. Refresh the page.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun injectDownloaderBundle() {
        try {
            val bundle = assets.open("musescore-downloader.js").bufferedReader(Charsets.UTF_8).use { it.readText() }
            val injection = """
                (function() {
                  if (window.__msdAndroidBundleLoaded) return;
                  window.__msdAndroidBundleLoaded = true;
                  $bundle
                })();
            """.trimIndent()
            webView.evaluateJavascript(injection) {
                val tokenArray = JSONArray()
                for ((key, token) in mediaTokens.entries) {
                    tokenArray.put(JSONArray().put(key).put(token))
                }
                webView.evaluateJavascript(
                    "window.MuseScoreDownloader && window.MuseScoreDownloader.acceptTokens($tokenArray);",
                    null
                )
                statusText.text = "MuseScore Downloader ready. Tap Download Generated PDF."
            }
        } catch (error: Exception) {
            statusText.text = "Could not load the PDF generator. Rebuild the Android JavaScript bundle."
        }
    }

    private fun captureMediaToken(request: WebResourceRequest) {
        val uri = request.url
        if (!isMuseScoreHost(uri.host.orEmpty()) || !uri.path.orEmpty().contains("/api/jmuse")) return

        val token = request.requestHeaders.entries
            .firstOrNull { it.key.equals("Authorization", ignoreCase = true) }?.value
            ?: return
        val id = uri.getQueryParameter("id") ?: return
        val index = uri.getQueryParameter("index") ?: return
        val type = uri.getQueryParameter("type") ?: return
        val key = "${id}_${type}_${index}"
        mediaTokens[key] = token

        // Deliver tokens immediately when the bundle has already been injected.
        runOnUiThread {
            if (::webView.isInitialized) {
                val js = "window.MuseScoreDownloader && window.MuseScoreDownloader.acceptToken(${JSONObject.quote(key)}, ${JSONObject.quote(token)});"
                webView.evaluateJavascript(js, null)
            }
        }
    }

    private fun shouldProxyMediaForCors(uri: Uri): Boolean {
        val host = uri.host.orEmpty().lowercase()
        val path = uri.path.orEmpty()
        val mediaPath = path.contains("scoredata", ignoreCase = true)
        if (!mediaPath) return false
        return host == "musescore.com" ||
            host.endsWith(".musescore.com") ||
            host == "s3.ultimate-guitar.com" ||
            host == "cdn.ustatik.com" ||
            host.endsWith(".wasabisys.com")
    }

    // The browser extension normally adds these CORS response headers with
    // declarativeNetRequest. A WebView has no extension API, so the Android
    // app proxies only the score-media requests that need those headers.
    private fun proxyMediaRequest(request: WebResourceRequest): WebResourceResponse {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(request.url.toString()).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 20000
                readTimeout = 30000
                requestMethod = request.method
                for ((name, value) in request.requestHeaders) {
                    if (!name.equals("Host", true) &&
                        !name.equals("Connection", true) &&
                        !name.equals("Content-Length", true)) {
                        setRequestProperty(name, value)
                    }
                }
                CookieManager.getInstance().getCookie(request.url.toString())?.let {
                    setRequestProperty("Cookie", it)
                }
            }

            val status = connection.responseCode
            val contentType = connection.contentType ?: "application/octet-stream"
            val mimeType = contentType.substringBefore(";").trim().ifBlank { "application/octet-stream" }
            val charset = Regex("charset=([^;]+)", RegexOption.IGNORE_CASE)
                .find(contentType)?.groupValues?.getOrNull(1)?.trim()?.trim('"') ?: "UTF-8"
            val headers = mutableMapOf<String, String>()
            for ((name, values) in connection.headerFields) {
                if (name != null && values != null && values.isNotEmpty() &&
                    !name.equals("X-Frame-Options", true) &&
                    !name.equals("Access-Control-Allow-Origin", true) &&
                    !name.equals("Access-Control-Allow-Credentials", true)) {
                    headers[name] = values.joinToString(",")
                }
            }
            val origin = request.requestHeaders.entries
                .firstOrNull { it.key.equals("Origin", true) }?.value
                ?: "https://musescore.com"
            headers["Access-Control-Allow-Origin"] = origin
            headers["Access-Control-Allow-Credentials"] = "true"
            headers["Access-Control-Allow-Methods"] = "GET, HEAD, OPTIONS"
            headers["Access-Control-Allow-Headers"] =
                request.requestHeaders.entries.firstOrNull {
                    it.key.equals("Access-Control-Request-Headers", true)
                }?.value ?: "Authorization, Content-Type, Range"
            headers["Access-Control-Expose-Headers"] = "Content-Length, Content-Type, Content-Range"
            headers["Vary"] = "Origin"

            val body = if (status >= 400) connection.errorStream else connection.inputStream
            WebResourceResponse(
                mimeType,
                charset,
                status,
                connection.responseMessage ?: "OK",
                headers,
                body ?: ByteArrayInputStream(ByteArray(0))
            )
        } catch (error: Exception) {
            val headers = mapOf(
                "Access-Control-Allow-Origin" to "https://musescore.com",
                "Access-Control-Allow-Credentials" to "true"
            )
            WebResourceResponse(
                "text/plain",
                "UTF-8",
                502,
                "Bad Gateway",
                headers,
                ByteArrayInputStream("Could not retrieve score media".toByteArray())
            )
        } finally {
            // The response stream owns the connection while WebView reads it.
        }
    }

    private fun isMuseScoreHost(host: String): Boolean =
        host == "musescore.com" || host.endsWith(".musescore.com")

    @JavascriptInterface
    fun onProgress(message: String, loading: Boolean, reset: Boolean) {
        runOnUiThread {
            if (::statusText.isInitialized) statusText.text = message
            if (reset && !loading) {
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    @JavascriptInterface
    fun beginPdfDownload(rawName: String): Boolean {
        synchronized(pdfLock) {
            return try {
                pdfOutput?.close()
                pdfOutput = null
                pendingPdfUri = null
                pendingLegacyPdf = null
                val name = sanitizePdfFilename(rawName)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                        put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: throw IllegalStateException("Could not create Downloads entry")
                    val stream = contentResolver.openOutputStream(uri, "w")
                        ?: throw IllegalStateException("Could not open Downloads entry")
                    pendingPdfUri = uri
                    pdfOutput = stream
                } else {
                    if (checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                        runOnUiThread {
                            Toast.makeText(this, "Allow storage permission, then tap Download Generated PDF again.", Toast.LENGTH_LONG).show()
                            requestPermissions(
                                arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE),
                                STORAGE_PERMISSION_REQUEST
                            )
                        }
                        throw SecurityException("Storage permission is required")
                    }
                    val directory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    if (!directory.exists() && !directory.mkdirs()) {
                        throw IllegalStateException("Could not create Downloads folder")
                    }
                    val file = File(directory, name)
                    pendingLegacyPdf = file
                    pdfOutput = FileOutputStream(file)
                }
                true
            } catch (error: Exception) {
                cleanupPdfSession()
                runOnUiThread { statusText.text = "Could not start PDF save: ${error.message}" }
                false
            }
        }
    }

    @JavascriptInterface
    fun appendPdfDownloadChunk(base64Chunk: String): Boolean {
        synchronized(pdfLock) {
            return try {
                val stream = pdfOutput ?: throw IllegalStateException("PDF save has not started")
                stream.write(Base64.decode(base64Chunk, Base64.DEFAULT))
                true
            } catch (error: Exception) {
                runOnUiThread { statusText.text = "Could not write PDF: ${error.message}" }
                false
            }
        }
    }

    @JavascriptInterface
    fun finishPdfDownload(): Boolean {
        synchronized(pdfLock) {
            return try {
                val stream = pdfOutput ?: throw IllegalStateException("PDF save has not started")
                stream.flush()
                stream.close()
                pdfOutput = null

                pendingPdfUri?.let { uri ->
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }
                    contentResolver.update(uri, values, null, null)
                }
                pendingLegacyPdf?.let { file ->
                    MediaScannerConnection.scanFile(
                        this,
                        arrayOf(file.absolutePath),
                        arrayOf("application/pdf"),
                        null
                    )
                }
                pendingPdfUri = null
                pendingLegacyPdf = null
                runOnUiThread {
                    statusText.text = "PDF saved to your Downloads folder."
                    Toast.makeText(this, "PDF saved to Downloads.", Toast.LENGTH_LONG).show()
                }
                true
            } catch (error: Exception) {
                cleanupPdfSession()
                runOnUiThread { statusText.text = "Could not finish saving PDF: ${error.message}" }
                false
            }
        }
    }

    @JavascriptInterface
    fun cancelPdfDownload() {
        synchronized(pdfLock) {
            cleanupPdfSession()
        }
    }

    private fun cleanupPdfSession() {
        try { pdfOutput?.close() } catch (_: Exception) { }
        pdfOutput = null
        pendingPdfUri?.let {
            try { contentResolver.delete(it, null, null) } catch (_: Exception) { }
        }
        pendingPdfUri = null
        pendingLegacyPdf?.let {
            try { if (it.exists()) it.delete() } catch (_: Exception) { }
        }
        pendingLegacyPdf = null
    }

    private fun sanitizePdfFilename(value: String): String {
        val cleaned = value.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("""[^A-Za-z0-9._ -]"""), "_")
            .trim()
            .take(120)
            .ifBlank { "musescore-sheet.pdf" }
        return if (cleaned.endsWith(".pdf", true)) cleaned else "$cleaned.pdf"
    }

    private fun loadAddressBar() {
        var value = addressBar.text.toString().trim()
        if (value.isBlank()) return
        if (!value.contains("://")) value = "https://$value"
        val uri = Uri.parse(value)
        if (uri.scheme != "https" && uri.scheme != "http") {
            Toast.makeText(this, "Please enter an HTTP or HTTPS address.", Toast.LENGTH_SHORT).show()
            return
        }
        webView.loadUrl(value)
    }

    private fun loadUrl(url: String) {
        addressBar.setText(url)
        webView.loadUrl(url)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        cleanupPdfSession()
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.destroy()
        }
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val STORAGE_PERMISSION_REQUEST = 4107
    }
}

private class PdfDownloadListener(
    private val context: Context,
    private val notify: (String) -> Unit
) : DownloadListener {
    override fun onDownloadStart(
        url: String, userAgent: String, contentDisposition: String,
        mimeType: String, contentLength: Long
    ) {
        val uri = Uri.parse(url)
        val isPdf = mimeType.equals("application/pdf", true) ||
            contentDisposition.contains(".pdf", true) ||
            uri.lastPathSegment?.endsWith(".pdf", true) == true
        if (!isPdf) { notify("This app currently downloads PDF files only."); return }
        if (uri.scheme != "https" && uri.scheme != "http") {
            notify("This download link is not supported."); return
        }
        try {
            val name = fileName(contentDisposition, uri)
            val request = DownloadManager.Request(uri).apply {
                setTitle(name)
                setDescription("Downloading PDF")
                setMimeType("application/pdf")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setAllowedOverMetered(true)
                setAllowedOverRoaming(false)
                addRequestHeader("User-Agent", userAgent)
                CookieManager.getInstance().getCookie(url)?.let { addRequestHeader("Cookie", it) }
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            }
            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            manager.enqueue(request)
            notify("PDF download started. Check your Downloads folder.")
        } catch (_: Exception) {
            notify("Could not start this PDF download. The site may require an in-page download.")
        }
    }

    private fun fileName(disposition: String, uri: Uri): String {
        val fromDisposition = Regex("""filename\*?=(?:UTF-8''|")?([^";]+)""", RegexOption.IGNORE_CASE)
            .find(disposition)?.groupValues?.getOrNull(1)
        val candidate = fromDisposition ?: uri.lastPathSegment?.takeIf { it.isNotBlank() }
            ?: "musescore-sheet.pdf"
        val cleaned = candidate.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("""[^A-Za-z0-9._ -]"""), "_").trim().take(120)
        return if (cleaned.endsWith(".pdf", true)) cleaned else "$cleaned.pdf"
    }
}
