package to.chatnoir.news

/**
 * 既知の広告・トラッカードメインの共有リスト（サフィックス一致）。
 * WebViewActivity のリクエスト遮断と、ArticleFetcher の記事画像フィルタで共用する。
 */
object AdBlock {

    /**
     * フィルタ対象外の許可ホスト（最小限）。
     * ラジオの edge-tts 合成先 speech.platform.bing.com は、フィルタ付きDNSで
     * 遮断されると合成が端末TTSへ落ちてしまうため、広告遮断の対象から外す。
     * ここに足すのはアプリ自身が使う必須ホストだけにすること（広告遮断を弱めない）。
     */
    private val ALLOWED_HOSTS = setOf(
        "speech.platform.bing.com"
    )

    /** ホスト名が許可リスト（フィルタ対象外）かどうか。完全一致のみ。 */
    fun isAllowedHost(host: String): Boolean =
        host.lowercase().trimEnd('.') in ALLOWED_HOSTS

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
        "adnwif.s3.amazonaws.com",
        // pureNews の AdDomainFilter から統合した日本の広告・計測ネットワーク等
        "popin.cc",
        "logly.co.jp",
        "gmossp-sp.jp",
        "nend.net",
        "ladsp.com",
        "genieessp.jp",
        "adstir.com",
        "kauli.net",
        "b92.yahoo.co.jp",
        "b97.yahoo.co.jp",
        "ads-twitter.com",
        "connect.facebook.net",
        "an.facebook.com",
        "adsrvr.org",
        "fout.jp",
        "bypass.jp",
        "ad-cloud.jp",
        "assoc-amazon.jp",
        "a8.net",
        "valuecommerce.com",
        "accesstrade.net",
        "moshimo.com",
        "appsflyer.com",
        "adjust.com",
        "chartbeat.com",
        "hotjar.com",
        "clarity.ms",
        "branch.io",
        "sentry.io",
        "piano.io",
        "tinypass.com",
        "googletagservices.com",
    )

    /** 広告系サブドメインの接頭辞（pureNews の AdDomainFilter から統合）。 */
    private val AD_SUBDOMAIN_PREFIXES = listOf(
        "ad.", "ads.", "adx.", "adserver.", "adsystem.", "pagead.",
        "tracking.", "tracker.", "analytics.", "metrics.", "pixel.",
        "beacon.", "ssp.", "dsp.", "rtb.", "prebid."
    )

    /** ファーストパーティドメインでも広告配信とみなすURLパス（pureNews から統合）。 */
    private val AD_URL_KEYWORDS = listOf(
        "/ads/", "/adserver", "/pagead/", "/doubleclick/", "/googlesyndication",
        "/prebid", "/sponsored/", "/affiliate/", "ad_unit=", "adslot=",
        "google_ads", "yads_"
    )

    /** PR・タイアップ等のプロモーション見出し（pureNews の isPromotionalHeadline）。 */
    private val PR_TITLE_REGEX = Regex(
        """^(\s*[\[\(【]?\s*(PR|AD|広告|タイアップ|Sponsored)\s*[\]\)】]?[\s:：\-]|.*【PR】)""",
        RegexOption.IGNORE_CASE
    )

    /** ホスト名がブロック対象（完全一致またはサブドメイン）かどうか。 */
    fun isBlockedHost(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        if (h.isEmpty()) return false
        if (isAllowedHost(h)) return false
        for (blocked in BLOCKED_HOSTS) {
            if (h == blocked || h.endsWith(".$blocked")) return true
        }
        return AD_SUBDOMAIN_PREFIXES.any { h.startsWith(it) }
    }

    /** URL全体が広告リクエストらしいかどうか（ホスト＋パス判定）。 */
    fun isBlockedUrl(url: String): Boolean {
        val lower = url.lowercase()
        val host = lower.substringAfter("://", "").substringBefore('/').substringBefore(':')
        if (host.isNotEmpty() && isAllowedHost(host)) return false
        if (host.isNotEmpty() && isBlockedHost(host)) return true
        return AD_URL_KEYWORDS.any { lower.contains(it) }
    }

    /** 見出しがPR・タイアップ等のプロモーションかどうか。 */
    fun isPromotionalHeadline(title: String): Boolean =
        PR_TITLE_REGEX.containsMatchIn(title)
}
