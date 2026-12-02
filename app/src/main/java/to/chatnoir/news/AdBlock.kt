package to.chatnoir.news

/**
 * 既知の広告・トラッカードメインの共有リスト（サフィックス一致）。
 * WebViewActivity のリクエスト遮断と、ArticleFetcher の記事画像フィルタで共用する。
 */
object AdBlock {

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

    /** ホスト名がブロック対象（完全一致またはサブドメイン）かどうか。 */
    fun isBlockedHost(host: String): Boolean {
        val h = host.lowercase()
        for (blocked in BLOCKED_HOSTS) {
            if (h == blocked || h.endsWith(".$blocked")) return true
        }
        return false
    }
}
