package to.chatnoir.news

import android.content.Context
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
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
    private const val KEY_FILTER_PR = "filter_pr"
    private const val KEY_READER_THEME = "reader_theme"
    private const val KEY_BGM_MIDI_PREFIX = "bgm_midi_"

    /** リーダー画面のテーマ（pureNews の ReaderThemeMode 相当）。 */
    enum class ReaderTheme(val label: String) {
        PAPER("ライト（紙面）"),
        SEPIA("セピア"),
        DARK("ダーク")
    }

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

    /** PR・タイアップ見出しを一覧から除外するか（pureNews の filterNativePr、既定ON）。 */
    fun filterPr(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_FILTER_PR, true)

    fun setFilterPr(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_FILTER_PR, enabled).apply()
    }

    fun readerTheme(context: Context): ReaderTheme {
        val name = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_READER_THEME, ReaderTheme.PAPER.name)
        return runCatching { ReaderTheme.valueOf(name ?: "") }
            .getOrDefault(ReaderTheme.PAPER)
    }

    fun setReaderTheme(context: Context, theme: ReaderTheme) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_READER_THEME, theme.name).apply()
    }

    /** カテゴリ別BGMの.midファイルURI（未指定はnull＝内蔵BGM）。 */
    fun bgmMidiUri(context: Context, channelName: String): String? =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_BGM_MIDI_PREFIX + channelName, null)

    fun bgmMidiName(context: Context, channelName: String): String? =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_BGM_MIDI_PREFIX + channelName + "_name", null)

    fun setBgmMidi(context: Context, channelName: String, uri: String?, name: String?) {
        val edit = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
        if (uri == null) {
            edit.remove(KEY_BGM_MIDI_PREFIX + channelName)
            edit.remove(KEY_BGM_MIDI_PREFIX + channelName + "_name")
        } else {
            edit.putString(KEY_BGM_MIDI_PREFIX + channelName, uri)
            edit.putString(KEY_BGM_MIDI_PREFIX + channelName + "_name", name)
        }
        edit.apply()
    }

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
            val built = build(context.applicationContext, mode)
            cached = built
            cachedMode = mode
            return built
        }
    }

    private fun build(context: Context, mode: DnsMode): OkHttpClient {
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
            base.dns(LoggingDns(context, mode, dns))
        } else {
            base.dns(LoggingDns(context, mode, Dns.SYSTEM))
        }
        return base.build()
    }

    /**
     * 許可ホスト（[AdBlock.isAllowedHost]、edge-tts の speech.platform.bing.com 等）
     * 専用のDNS。フィルタ付きDNS（AdGuard等）を通さず、まず端末の通常DNS、
     * 失敗・sinkhole（0.0.0.0 / ::）ならフィルタなしDoH（Google、ブートストラップIP直結）、
     * それも失敗したら直近に成功したアドレスのキャッシュで解決する。
     * 実機で「冒頭は合成OK、途中から UnknownHostException」となった対策で、
     * 一度解決できればその後のDNS不調でも合成を続けられる。
     * 許可ホスト以外には使わないこと（広告遮断を弱めないため）。
     */
    val allowedHostDns: Dns = object : Dns {
        private val cache = ConcurrentHashMap<String, List<InetAddress>>()

        @Volatile
        private var unfilteredDoh: Dns? = null

        private fun doh(): Dns {
            unfilteredDoh?.let { return it }
            synchronized(this) {
                unfilteredDoh?.let { return it }
                val bootstrap = OkHttpClient.Builder()
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(15, TimeUnit.SECONDS)
                    .build()
                val built = DnsOverHttps.Builder()
                    .client(bootstrap)
                    .url("https://dns.google/dns-query".toHttpUrl())
                    .bootstrapDnsHosts(
                        listOf("8.8.8.8", "8.8.4.4").map { InetAddress.getByName(it) }
                    )
                    .build()
                unfilteredDoh = built
                return built
            }
        }

        private fun usable(addresses: List<InetAddress>): List<InetAddress> =
            addresses.filter {
                val host = it.hostAddress
                host != "0.0.0.0" && host != "::" && host != "0:0:0:0:0:0:0:0"
            }

        override fun lookup(hostname: String): List<InetAddress> {
            val host = hostname.lowercase().trimEnd('.')
            var lastError: Exception? = null
            // 1) 端末の通常DNS（フィルタ付きDoHは通らない）
            // 2) フィルタなしDoH
            for (resolver in listOf<() -> Dns>({ Dns.SYSTEM }, { doh() })) {
                try {
                    val result = usable(resolver().lookup(host))
                    if (result.isNotEmpty()) {
                        cache[host] = result
                        return result
                    }
                    lastError = UnknownHostException("sinkholed: $host")
                } catch (e: Exception) {
                    lastError = e
                }
            }
            // 3) 直近に成功したアドレス（DNSが途中から引けなくなった場合の保険）
            cache[host]?.let { return it }
            throw lastError ?: UnknownHostException(host)
        }
    }

    /**
     * DNS解決を記録するラッパー（pureNews のDNSログ相当）。
     * AdGuard等が広告ドメインを 0.0.0.0 / :: へ向けたら「遮断」として記録する。
     * 既知の広告ホストも遮断扱いで記録する（解決自体は下位リゾルバに任せる）。
     */
    private class LoggingDns(
        private val context: Context,
        private val mode: DnsMode,
        private val delegate: Dns
    ) : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val start = System.currentTimeMillis()
            // 許可ホスト（edge-tts等）はフィルタ付きDNSを通さず専用経路で解決する
            if (AdBlock.isAllowedHost(hostname)) {
                return try {
                    val result = allowedHostDns.lookup(hostname)
                    DnsLogStore.record(
                        context, hostname, blocked = false,
                        reason = "許可リスト（フィルタ対象外）",
                        latencyMs = System.currentTimeMillis() - start,
                        modeLabel = mode.label
                    )
                    result
                } catch (e: Exception) {
                    DnsLogStore.record(
                        context, hostname, blocked = true,
                        reason = "解決失敗（許可リスト）",
                        latencyMs = System.currentTimeMillis() - start,
                        modeLabel = mode.label
                    )
                    throw e
                }
            }
            return try {
                val result = delegate.lookup(hostname)
                val latency = System.currentTimeMillis() - start
                val sinkholed = result.isNotEmpty() && result.all { isSinkhole(it) }
                val knownAd = AdBlock.isBlockedHost(hostname)
                DnsLogStore.record(
                    context, hostname,
                    blocked = sinkholed || knownAd,
                    reason = when {
                        sinkholed -> "${mode.label}が遮断"
                        knownAd -> "既知の広告・トラッカー"
                        else -> "解決成功"
                    },
                    latencyMs = latency,
                    modeLabel = mode.label
                )
                result
            } catch (e: Exception) {
                DnsLogStore.record(
                    context, hostname, blocked = true,
                    reason = "解決失敗（遮断の可能性）",
                    latencyMs = System.currentTimeMillis() - start,
                    modeLabel = mode.label
                )
                throw e
            }
        }

        private fun isSinkhole(address: InetAddress): Boolean {
            val host = address.hostAddress ?: return false
            return host == "0.0.0.0" || host == "::" || host == "0:0:0:0:0:0:0:0"
        }
    }

    /**
     * 任意ドメインを現在のDNS設定で解決する（DNSシールド画面のライブ検証用）。
     * 戻り値は (応答IP一覧, 遮断かどうか, 応答ms)。解決失敗時は null。
     */
    fun lookupHost(context: Context, hostname: String): Triple<List<String>, Boolean, Long>? {
        val host = hostname.trim().lowercase()
            .removePrefix("https://").removePrefix("http://")
            .substringBefore('/').substringBefore(':')
        if (host.isEmpty()) return null
        val start = System.currentTimeMillis()
        return try {
            val addresses = get(context).dns.lookup(host)
            val ips = addresses.mapNotNull { it.hostAddress }
            val blocked = addresses.isNotEmpty() && addresses.all {
                val h = it.hostAddress
                h == "0.0.0.0" || h == "::" || h == "0:0:0:0:0:0:0:0"
            } || AdBlock.isBlockedHost(host)
            Triple(ips, blocked, System.currentTimeMillis() - start)
        } catch (e: Exception) {
            null
        }
    }

    /** リダイレクト先URLを1回だけ解決する（Yahoo! pickup 等の展開用）。 */
    fun resolveRedirect(context: Context, url: String): String? {
        return try {
            val noRedirect = get(context).newBuilder().followRedirects(false).build()
            val request = Request.Builder().url(url).head().build()
            noRedirect.newCall(request).execute().use { response ->
                if (response.code in 300..399) {
                    val location = response.header("Location") ?: return null
                    response.request.url.resolve(location)?.toString()
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            null
        }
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
