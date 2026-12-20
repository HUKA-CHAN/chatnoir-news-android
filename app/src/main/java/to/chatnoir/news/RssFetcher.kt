package to.chatnoir.news

import android.content.Context
import android.text.Html
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors

data class NewsItem(
    val title: String,
    val link: String,
    val pubDate: String,
    val source: String
)

/**
 * RSS を取得して記事一覧にする。通信はフィルタ付きDNS経由。
 * pureNews 統合: チャンネルの全ソース（Google/Yahoo!/ライブドア/GIGAZINE等）を
 * 並行取得して統合し、リンク・見出しで重複排除、新しい順に並べる。
 * 1ソースが失敗しても他が取れれば一覧を返す。全滅時のみ例外。
 */
object RssFetcher {

    fun fetch(context: Context, channel: Channel): List<NewsItem> {
        val filterPr = Prefs.filterPr(context)
        val sources = channel.sources
        if (sources.size == 1) {
            return parse(NetClient.getText(context, sources[0].url), sources[0].name, filterPr)
        }
        val pool = Executors.newFixedThreadPool(sources.size.coerceAtMost(4))
        try {
            val futures = sources.map { source ->
                pool.submit(Callable {
                    runCatching {
                        parse(NetClient.getText(context, source.url), source.name, filterPr)
                    }.getOrNull()
                })
            }
            val merged = mutableListOf<NewsItem>()
            var anySuccess = false
            for (future in futures) {
                val items = runCatching { future.get() }.getOrNull()
                if (items != null) {
                    anySuccess = true
                    merged.addAll(items)
                }
            }
            if (!anySuccess) throw IllegalStateException("全RSSソースの取得に失敗: ${channel.id}")
            val seenLinks = mutableSetOf<String>()
            val seenTitles = mutableListOf<String>()
            val deduped = merged.filter { item ->
                if (!seenLinks.add(item.link)) return@filter false
                if (TitleDedup.isDuplicate(item.title, seenTitles)) return@filter false
                seenTitles.add(item.title)
                true
            }
            return deduped.sortedByDescending { parsePubDateMillis(it.pubDate) }
        } finally {
            pool.shutdown()
        }
    }


    /** RFC822 / ISO8601 両対応で pubDate をミリ秒化する。読めなければ 0。 */
    fun parsePubDateMillis(raw: String): Long {
        if (raw.isBlank()) return 0L
        val patterns = listOf(
            "EEE, dd MMM yyyy HH:mm:ss z",
            "EEE, dd MMM yyyy HH:mm:ss Z",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd HH:mm:ss"
        )
        for (pattern in patterns) {
            try {
                val format = SimpleDateFormat(pattern, Locale.US)
                if (pattern.endsWith("'Z'")) {
                    format.timeZone = java.util.TimeZone.getTimeZone("UTC")
                }
                return format.parse(raw.trim())?.time ?: continue
            } catch (e: Exception) {
                // 次のパターンを試す
            }
        }
        return 0L
    }

    fun parse(
        xml: String,
        fallbackSource: String = "",
        filterPr: Boolean = false
    ): List<NewsItem> {
        val items = mutableListOf<NewsItem>()
        val seenLinks = mutableSetOf<String>()
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(StringReader(xml))
        var event = parser.eventType
        var inItem = false
        var title = ""
        var link = ""
        var pubDate = ""
        var source = ""
        var tag = ""
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    tag = parser.name
                    if (tag == "item") {
                        inItem = true
                        title = ""; link = ""; pubDate = ""; source = ""
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inItem) {
                        val text = parser.text ?: ""
                        when (tag) {
                            "title" -> title += text
                            "link" -> link += text
                            "pubDate" -> pubDate += text
                            "source" -> source += text
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "item") {
                        inItem = false
                        val cleanLink = link.trim()
                        val cleanSource = decode(source).trim().ifBlank { fallbackSource }
                        var cleanTitle = decode(title).trim()
                        // Google News の見出し末尾「 - 配信元名」を取り除く
                        if (cleanSource.isNotEmpty() && cleanTitle.endsWith(" - $cleanSource")) {
                            cleanTitle = cleanTitle.removeSuffix(" - $cleanSource").trim()
                        }
                        if (filterPr && AdBlock.isPromotionalHeadline(cleanTitle)) {
                            // PR・タイアップ見出しは除外（設定でOFF可能）
                        } else if (cleanTitle.isNotEmpty() && cleanLink.isNotEmpty() && seenLinks.add(cleanLink)) {
                            items.add(NewsItem(cleanTitle, cleanLink, pubDate.trim(), cleanSource))
                        }
                    }
                    tag = ""
                }
            }
            event = parser.next()
        }
        return items
    }

    private fun decode(text: String): String =
        Html.fromHtml(text, Html.FROM_HTML_MODE_LEGACY).toString()
}

/**
* 見出しの重複判定。トップとカテゴリ、あるいはソース違いで同じ記事が
* 並ぶことがある。リンクも見出しも完全一致しないことが多い
* （末尾の媒体名「（産経新聞）」の有無、句読点や全角半角の違い）ため、
* 正規化したうえでバイグラムの類似度でも判定する。
*/
object TitleDedup {

/** 媒体名サフィックス・装飾・句読点・空白を落として比較用に正規化する。 */
fun normalize(title: String): String {
var t = title.lowercase(Locale.ROOT)
t = t.replace(Regex("[（(\\]]{1,20}[）)】\\]]\\s*$"), "")
t = t.replace(Regex("^[\\]]{1,10}[】\\]]"), "")
t = t.map { c ->
when (c) {
in 'ａ'..'ｚ' -> 'a' + (c - 'ａ')
in 'Ａ'..'Ｚ' -> 'a' + (c - 'Ａ')
in '０'..'９' -> '0' + (c - '０')
else -> c
}
}.joinToString("")
return t.filter { it.isLetterOrDigit()}
}

/** [title] が既出見出しのどれかと同一記事らしいか。 */
fun isDuplicate(title: String, seenTitles: List<String>): Boolean {
val normalized = normalize(title)
if (normalized.isEmpty()) return true
return seenTitles.any { seen ->
val other = normalize(seen)
other.isNotEmpty() && (normalized == other || similarity(normalized, other) >= 0.8 ||
longestCommonSubstring(normalized, other).let { common ->
common >= 9 && common * 5 >= minOf(normalized.length, other.length) * 3
})
}
}

/** バイグラムのDice係数。短い見出しは完全一致のみで判定する。 */
private fun similarity(a: String, b: String): Double {
if (a.length < 8 || b.length < 8) return 0.0
fun bigrams(s: String): Set<String> =
(0 until s.length - 1).map { s.substring(it, it + 2)}.toSet()
val setA = bigrams(a)
val setB = bigrams(b)
if (setA.isEmpty() || setB.isEmpty()) return 0.0
return 2.0 * setA.intersect(setB).size / (setA.size + setB.size)
}
/** 最長共通部分文字列の長さ。「市営住宅火災で9人を搬送」と「市営住宅火災で9人負傷か」のような言い換え同一記事用。 */
private fun longestCommonSubstring(a: String, b: String): Int {
if (a.isEmpty() || b.isEmpty()) return 0
var prev = IntArray(b.length + 1)
var best = 0
for (i in 1..a.length) {
val cur = IntArray(b.length + 1)
for (j in 1..b.length) {
if (a[i - 1] == b[j - 1]) {
cur[j] = prev[j - 1] + 1
if (cur[j] > best) best = cur[j]
}
}
prev = cur
}
return best
}
}
