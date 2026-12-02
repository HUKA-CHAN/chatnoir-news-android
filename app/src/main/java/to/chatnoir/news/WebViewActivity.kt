package to.chatnoir.news

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import java.io.ByteArrayInputStream

/**
 * 元記事をアプリ内で開く画面。
 * WebView はフィルタ付きDNSクライアントを使えないため、既知の広告・トラッカー
 * ホストへのリクエストを shouldInterceptRequest で遮断する。
 */
class WebViewActivity : AppCompatActivity() {

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL).orEmpty()
        val webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadsImagesAutomatically = true
            webViewClient = AdBlockWebViewClient()
        }
        setContentView(webView)
        if (url.isNotBlank()) webView.loadUrl(url)
    }

    private class AdBlockWebViewClient : WebViewClient() {
        override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest?
        ): WebResourceResponse? {
            val host = request?.url?.host?.lowercase() ?: return null
            if (isAdHost(host)) {
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            }
            return null
        }

        private fun isAdHost(host: String): Boolean {
            for (blocked in BLOCKED_HOSTS) {
                if (host == blocked || host.endsWith(".$blocked")) return true
            }
            return false
        }
    }

    companion object {
        const val EXTRA_URL = "url"

        /** 既知の広告・トラッカードメイン（サフィックス一致で遮断）。 */
        private val BLOCKED_HOSTS = listOf(
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "google-analytics.com",
            "googletagmanager.com",
            "googletagservices.com",
            "amazon-adsystem.com",
            "facebook.net",
            "scorecardresearch.com",
            "adservice.google.com",
            "ads.yahoo.com",
            "advertising.com",
            "adnxs.com",
            "adsrvr.org",
            "criteo.com",
            "criteo.net",
            "pubmatic.com",
            "rubiconproject.com",
            "openx.net",
            "casalemedia.com",
            "taboola.com",
            "outbrain.com",
            "smartadserver.com",
            "adform.net",
            "fluct.jp",
            "geniee.co.jp",
            "i-mobile.co.jp",
            "adingo.jp",
            "microad.jp",
            "impact-ad.jp",
            "yads.yahoo.co.jp",
            "analytics.yahoo.co.jp",
            "mathtag.com",
            "rlcdn.com",
            "demdex.net",
            "omtrdc.net",
            "everesttech.net",
            "krxd.net",
            "bluekai.com",
            "exelator.com",
            "quantserve.com",
            "moatads.com",
            "z.moatads.com",
            "lijit.com",
            "sharethrough.com",
            "teads.tv",
            "unrulyx.com",
            "spotxchange.com",
            "springserve.com",
            "adcolony.com",
            "applovin.com",
            "unityads.unity3d.com",
            "vungle.com",
            "chartboost.com",
            "inmobi.com",
            "smaato.net",
            "mopub.com",
            "pangle.io",
            "adnwif.s3.amazonaws.com"
        )
    }
}
