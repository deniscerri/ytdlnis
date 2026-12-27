package com.deniscerri.ytdl.ui.more.cookies

import android.annotation.SuppressLint
import android.app.Application
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.view.MenuItem
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.core.view.children
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.viewmodel.CookieViewModel
import com.deniscerri.ytdl.ui.BaseActivity
import com.deniscerri.ytdl.util.Extensions.isYoutubeURL
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


open class WebViewActivity : BaseActivity() {
    private lateinit var cookiesViewModel: CookieViewModel
    private var webView: WebView? = null
    private lateinit var toolbar: MaterialToolbar
    private lateinit var generateBtn: MaterialButton
    private lateinit var cookieManager: CookieManager
    private lateinit var url: String
    private lateinit var description: String
    private lateinit var cookies: String
    // YTindir: the browser the pages (and so the logins) are opened as
    @Volatile private var userAgent: String? = null
    private lateinit var webViewClient: WebViewClient
    private lateinit var preferences: SharedPreferences

    @SuppressLint("SetJavaScriptEnabled")
    public override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.deniscerri.ytdl.util.FloatingNavUtil.prewarmWebView(this)
        setContentView(R.layout.webview_activity)
        url = intent.getStringExtra("url") ?: return finish()
        description = intent.getStringExtra("description") ?: ""

        val incognito = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Application.getProcessName()
        } else {
            this@WebViewActivity.packageName
        }.endsWith(":incognito_process")

        cookiesViewModel = ViewModelProvider(this)[CookieViewModel::class.java]
        lifecycleScope.launch {
            val appbar = findViewById<AppBarLayout>(R.id.webview_appbarlayout)
            toolbar = appbar.findViewById(R.id.webviewToolbar)
            generateBtn = toolbar.findViewById(R.id.generate)

            if (!url.isYoutubeURL()) {
                toolbar.menu.children.firstOrNull { it.itemId == R.id.get_data_sync_id }?.isVisible = false
            }

            toolbar.menu.children.firstOrNull { it.itemId == R.id.get_data_sync_id }?.isVisible = false

            toolbar.setOnMenuItemClickListener { m : MenuItem ->
                when(m.itemId) {
                    R.id.desktop -> {
                        m.isChecked = !m.isChecked
                        webView.apply {
                            if (this == null) {
                                m.isChecked = false
                                return@apply
                            }

                            configureDesktopMode(this, m.isChecked)
                            this.reload()
                        }
                    }
                    else -> {}
                }
                true
            }

            preferences = PreferenceManager.getDefaultSharedPreferences(this@WebViewActivity)

            toolbar.setNavigationOnClickListener {
                finishAndRemoveTask()
            }

            val backCallback = object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (webView?.canGoBack() == true) {
                        webView?.goBack()
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }

            onBackPressedDispatcher.addCallback(this@WebViewActivity, backCallback)

            generateBtn.setOnClickListener {
                generateBtn.isEnabled = false
                if (url.contains("youtube.com")) {
                    //redirect to robots.txt so cookies last longer for youtube
                    webView?.loadUrl("https://www.youtube.com/robots.txt")
                } else {
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            generateCookies()
                        }
                    }
                }

            }

            cookieManager = CookieManager.getInstance()

            if (savedInstanceState == null) {
                cookieManager.flush()
            }
            if (incognito) {
                cookieManager.removeAllCookies(null)
            }

            webView = findViewById<WebView>(R.id.webview)
            webView?.apply {
                settings.run {
                    javaScriptEnabled = true
                    javaScriptCanOpenWindowsAutomatically = true

                    if (!incognito) {
                        cacheMode = WebSettings.LOAD_DEFAULT
                        domStorageEnabled = true
                        setGeolocationEnabled(true)
                    } else {
                        cacheMode = WebSettings.LOAD_NO_CACHE
                        domStorageEnabled = false
                        setGeolocationEnabled(false)
                        WebStorage.getInstance().deleteAllData()

                        clearHistory()
                        clearCache(true)
                        clearFormData()
                    }

                    if (Build.VERSION.SDK_INT >= 26) {
                        safeBrowsingEnabled = true
                    }
                }

                cookieManager.setAcceptCookie(true)
                cookieManager.setAcceptThirdPartyCookies(this, true)

                this.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        com.deniscerri.ytdl.util.FloatingNavUtil.restoreNightMode(this@WebViewActivity)
                        webView = view
                        super.onPageFinished(view, url)
                        runCatching { userAgent = view?.settings?.userAgentString }
                        runCatching {
                            toolbar.title = view?.title ?: ""
                            cookies = cookieManager.getCookie(view?.url)
                        }

                        if (url?.contains("robots.txt") == true) {
                            lifecycleScope.launch {
                                withContext(Dispatchers.IO) {
                                    generateCookies()
                                }
                            }
                        }
                    }

                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        if (request?.url?.scheme?.contains("http") == false) {
                            return true
                        }
                        return super.shouldOverrideUrlLoading(view, request)
                    }
                }
                this.webChromeClient = object : WebChromeClient() {}
            }
        }

        // YTindir: Instagram is opened as the same (desktop) browser the downloads use it as, see
        // SocialMediaUtil.instagramUserAgent
        if (url.contains("instagram.com")) {
            webView?.settings?.userAgentString = com.deniscerri.ytdl.util.SocialMediaUtil.instagramUserAgent(this)
        }
        webView?.loadUrl(url)
    }

    private suspend fun generateCookies() = withContext(Dispatchers.IO) {
        // YTindir: Instagram is used later as this same browser, so the login isn't thrown out
        if (url.contains("instagram.com")) {
            com.deniscerri.ytdl.util.SocialMediaUtil.saveInstagramLoginUserAgent(this@WebViewActivity, userAgent)
        }
        val cookies = cookiesViewModel.getCookiesFromDB(url).getOrNull()
        if (cookies == null) {
            // stay open, the user may not have finished signing in yet
            withContext(Dispatchers.Main) {
                Toast.makeText(this@WebViewActivity, R.string.no_cookies_found, Toast.LENGTH_LONG).show()
            }
        }
        cookies?.let {
            runCatching {
                cookiesViewModel.insert(
                    com.deniscerri.ytdl.database.models.CookieItem(
                        0,
                        url,
                        it,
                        description,
                        true
                    )
                )
                cookiesViewModel.updateCookiesFile()
            }.onFailure {
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@WebViewActivity,
                        "Something went wrong",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
        withContext(Dispatchers.Main) {
            this@WebViewActivity.setResult(RESULT_OK)
            this@WebViewActivity.finish()
        }
    }



    private fun configureDesktopMode(webView: WebView, desktop: Boolean) {
        webView.settings.apply {
            if (desktop) {
                userAgentString = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/114.0.0.0 Safari/537.36"
                useWideViewPort = true
                loadWithOverviewMode = true
            } else {
                userAgentString = WebSettings.getDefaultUserAgent(webView.context)
                useWideViewPort = false
                loadWithOverviewMode = false
            }
        }
    }



    companion object {
        const val TAG = "WebViewActivity"
    }

    data class CookieItem(
        val domain: String = "",
        val name: String = "",
        val value: String = "",
        val includeSubdomains: Boolean = true,
        val path: String = "/",
        val secure: Boolean = true,
        val expiry: Long = 0L,
    ) {
        constructor(
            url: String,
            name: String,
            value: String
        ) : this(domain = url.replace(Regex("""http(s)?://(\w*(www|m|account|sso))?|/.*"""), ""), name = name, value = value)

        fun toNetscapeFormat(): String {
            val stringList = listOf(domain,
                includeSubdomains.toString().uppercase(),
                path,
                secure.toString().uppercase(),
                expiry.toString(),
                name,
                value)

            val builder = StringBuilder(stringList.first())

            for (s in stringList.subList(1, stringList.size)) {
                if (s.isNotEmpty()) {
                    if (builder.isNotEmpty())
                        builder.append("\u0009")
                    builder.append(s)
                }
            }
            return builder.toString()
        }
    }

}