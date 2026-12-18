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
            val seenTitles = mutableSetOf<String>()
            val deduped = merged.filter { item ->
                seenLinks.add(item.link) && seenTitles.add(normalizeTitle(item.title))
            }
            return deduped.sortedByDescending { parsePubDateMillis(it.pubDate) }
        } finally {
            pool.shutdown()
        }
    }

    private fun normalizeTitle(title: String): String =
        title.lowercase(Locale.ROOT).replace(Regex("""[\s　]+"""), "")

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
