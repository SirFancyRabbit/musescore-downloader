package com.sirfancyrabbit.musescorepdf

import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var addressBar: EditText
    private lateinit var progressBar: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    addressBar.setText(url.orEmpty())
                    progressBar.visibility = View.VISIBLE
                    progressBar.progress = 0
                }
                override fun onPageFinished(view: WebView?, url: String?) {
                    addressBar.setText(url.orEmpty())
                    progressBar.visibility = View.GONE
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressBar.progress = newProgress
                    progressBar.visibility = if (newProgress >= 100) View.GONE else View.VISIBLE
                }
            }
            setDownloadListener(PdfDownloadListener(this@MainActivity) { message ->
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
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
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.destroy()
        }
        super.onDestroy()
    }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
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
