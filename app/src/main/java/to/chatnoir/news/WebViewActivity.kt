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
            if (AdBlock.isBlockedHost(host)) {
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            }
            return null
        }
    }

    companion object {
        const val EXTRA_URL = "url"
    }
}
