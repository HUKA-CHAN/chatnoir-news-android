package to.chatnoir.news

import android.content.Context
import android.text.Html
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader

data class NewsItem(
    val title: String,
    val link: String,
    val pubDate: String,
    val source: String
)

/** Google News RSS を取得して記事一覧にする。通信はフィルタ付きDNS経由。 */
object RssFetcher {

    fun fetch(context: Context, channel: Channel): List<NewsItem> {
        val xml = NetClient.getText(context, channel.url)
        return parse(xml)
    }

    fun parse(xml: String): List<NewsItem> {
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
                        val cleanSource = decode(source).trim()
                        var cleanTitle = decode(title).trim()
                        // Google News の見出し末尾「 - 配信元名」を取り除く
                        if (cleanSource.isNotEmpty() && cleanTitle.endsWith(" - $cleanSource")) {
                            cleanTitle = cleanTitle.removeSuffix(" - $cleanSource").trim()
                        }
                        if (cleanTitle.isNotEmpty() && cleanLink.isNotEmpty() && seenLinks.add(cleanLink)) {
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
