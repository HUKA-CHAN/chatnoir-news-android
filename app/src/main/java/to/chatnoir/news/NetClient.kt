package to.chatnoir.news

import android.content.Context
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/** 設定（DNSモード、チャンネル構成、フォント、文字サイズ）の保存。 */
object Prefs {

    /** フォント選択。同梱の BIZ UDPゴシックか、端末のシステムフォント設定か。 */
    enum class FontChoice(val label: String) {
        BUNDLED("BIZ UDPゴシック（同梱）"),
        SYSTEM("端末の設定に従う")
    }

    /** 文字サイズ選択。scale は各 TextView の基準サイズ（sp）への倍率。 */
    enum class TextSizeChoice(val label: String, val scale: Float) {
        SMALL("小", 0.85f),
        STANDARD("標準", 1.0f),
        LARGE("大", 1.15f),
        XLARGE("特大", 1.3f)
    }

    private const val FILE = "news_prefs"
    private const val KEY_DNS_MODE = "dns_mode"
    private const val KEY_CHANNELS = "channels_state"
    private const val KEY_FONT_MODE = "font_mode"
    private const val KEY_TEXT_SIZE = "text_size"

    fun dnsMode(context: Context): NetClient.DnsMode {
        val name = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_DNS_MODE, NetClient.DnsMode.ADGUARD.name)
        return runCatching { NetClient.DnsMode.valueOf(name ?: "") }
            .getOrDefault(NetClient.DnsMode.ADGUARD)
    }

    fun setDnsMode(context: Context, mode: NetClient.DnsMode) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_DNS_MODE, mode.name).apply()
        NetClient.invalidate()
    }

    /** フォント選択（キー: font_mode、デフォルト: BUNDLED = BIZ UDPゴシック同梱）。 */
    fun fontChoice(context: Context): FontChoice {
        val name = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_FONT_MODE, FontChoice.BUNDLED.name)
        return runCatching { FontChoice.valueOf(name ?: "") }
            .getOrDefault(FontChoice.BUNDLED)
    }

    fun setFontChoice(context: Context, choice: FontChoice) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_FONT_MODE, choice.name).apply()
    }

    /** 文字サイズ選択（キー: text_size、値は enum 名、デフォルト: STANDARD = 標準 1.0倍）。 */
    fun textSizeChoice(context: Context): TextSizeChoice {
        val name = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_TEXT_SIZE, TextSizeChoice.STANDARD.name)
        return runCatching { TextSizeChoice.valueOf(name ?: "") }
            .getOrDefault(TextSizeChoice.STANDARD)
    }

    fun setTextSizeChoice(context: Context, choice: TextSizeChoice) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_TEXT_SIZE, choice.name).apply()
    }

    /** 現在の文字サイズ倍率。 */
    fun textScale(context: Context): Float = textSizeChoice(context).scale

    fun channelsState(context: Context): String? =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_CHANNELS, null)

    fun setChannelsState(context: Context, value: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_CHANNELS, value).apply()
    }
}

/**
 * アプリ内の全HTTP通信（RSS・記事・画像・天気）を担う共有クライアント。
 * DNSは設定に応じてフィルタ付きリゾルバを DNS over HTTPS で使う。
 * 広告・トラッカー・危険サイトのドメインは名前解決の段階で遮断される。
 */
object NetClient {

    enum class DnsMode(val label: String, val dohUrl: String?, val bootstrapIps: List<String>) {
        ADGUARD("AdGuard（標準）", "https://dns.adguard-dns.com/dns-query", listOf("94.140.14.14", "94.140.15.15")),
        ADGUARD_FAMILY("AdGuard（ファミリー）", "https://family.adguard-dns.com/dns-query", listOf("94.140.14.15", "94.140.15.16")),
        QUAD9("Quad9（セキュリティのみ）", "https://dns.quad9.net/dns-query", listOf("9.9.9.9", "149.112.112.112")),
        NONE("フィルタなし（通常のDNS）", null, emptyList())
    }

    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"

    @Volatile
    private var cached: OkHttpClient? = null

    @Volatile
    private var cachedMode: DnsMode? = null

    fun invalidate() {
        cached = null
        cachedMode = null
    }

    fun get(context: Context): OkHttpClient {
        val mode = Prefs.dnsMode(context)
        cached?.let { if (cachedMode == mode) return it }
        synchronized(this) {
            cached?.let { if (cachedMode == mode) return it }
            val built = build(mode)
            cached = built
            cachedMode = mode
            return built
        }
    }

    private fun build(mode: DnsMode): OkHttpClient {
        val base = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder()
                        .header("User-Agent", USER_AGENT)
                        .header("Accept-Language", "ja,en;q=0.8")
                        .build()
                )
            }
        val dohUrl = mode.dohUrl
        if (dohUrl != null) {
            // DoHサーバー自体の解決はブートストラップIPで直接行う
            val bootstrap = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
            val dns = DnsOverHttps.Builder()
                .client(bootstrap)
                .url(dohUrl.toHttpUrl())
                .bootstrapDnsHosts(mode.bootstrapIps.map { InetAddress.getByName(it) })
                .build()
            base.dns(dns)
        }
        return base.build()
    }

    /** GETして本文を文字列で返す（失敗時は例外）。 */
    fun getText(context: Context, url: String): String {
        val request = Request.Builder().url(url).build()
        get(context).newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}: $url" }
            return response.body?.string() ?: throw IllegalStateException("空の応答: $url")
        }
    }

    /** GETしてバイト列を返す。maxBytes を超えた分は切り捨てる（失敗時は例外）。 */
    fun getBytes(context: Context, url: String, maxBytes: Int): ByteArray {
        val request = Request.Builder().url(url).build()
        get(context).newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}: $url" }
            val body = response.body ?: throw IllegalStateException("空の応答: $url")
            body.byteStream().use { input ->
                val buffer = ByteArray(16 * 1024)
                val out = java.io.ByteArrayOutputStream()
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    val remain = maxBytes - out.size()
                    if (remain <= 0) break
                    out.write(buffer, 0, minOf(read, remain))
                    if (out.size() >= maxBytes) break
                }
                return out.toByteArray()
            }
        }
    }
}
