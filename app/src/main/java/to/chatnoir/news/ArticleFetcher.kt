package to.chatnoir.news

import android.content.Context
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

data class Article(
    val title: String,
    val body: String,
    val resolvedUrl: String
)

/**
 * ニュース記事のリンク先ページから本文テキストを抽出する（ラジオ版 ArticleFetcher の移植）。
 * 取得は NetClient（フィルタ付きDNS）経由でHTMLを取り、jsoup で解析する。
 */
object ArticleFetcher {

    private const val MIN_BODY_CHARS = 100

    /**
     * 記事を取得する。Google News のリンクは配信元URLへ解決してから取得する。
     * 解決先で取れなければ元のURLでも試す。どちらも取れなければ null。
     */
    fun fetchArticle(context: Context, url: String): Article? {
        if (url.isBlank()) return null
        val candidates = mutableListOf<String>()
        if (GoogleNewsResolver.isGoogleNewsUrl(url)) {
            GoogleNewsResolver.resolve(context, url)?.let { candidates.add(it) }
        }
        candidates.add(url)
        for (candidate in candidates.distinct()) {
            val article = fetchFromUrl(context, candidate)
            if (article != null) return article
        }
        return null
    }

    /** ページの og:image を返す（サムネイル用）。取れなければ null。 */
    fun fetchOgImage(context: Context, pageUrl: String): String? {
        return try {
            val html = NetClient.getText(context, pageUrl)
            val doc = Jsoup.parse(html, pageUrl)
            doc.selectFirst("meta[property=og:image]")?.attr("abs:content")
                ?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            null
        }
    }

    private fun fetchFromUrl(context: Context, url: String): Article? {
        return try {
            val html = NetClient.getText(context, url)
            val doc = Jsoup.parse(html, url)
            extract(doc, url)
        } catch (e: Exception) {
            null
        }
    }

    private fun extract(doc: Document, url: String): Article? {
        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: doc.title().trim()
        doc.select("script, style, nav, header, footer, aside, form, iframe, noscript, svg, button").remove()
        val root = pickContentRoot(doc.body() ?: return null)
        val paragraphs = root.select("p")
            .map { it.text().trim() }
            .filter { it.length >= 30 }
        val text = if (paragraphs.isNotEmpty()) {
            paragraphs.joinToString("\n\n")
        } else {
            root.text().trim()
        }
        val cleaned = text.replace("[ \t]+".toRegex(), " ")
            .replace("\n{3,}".toRegex(), "\n\n")
            .trim()
        if (cleaned.length < MIN_BODY_CHARS) return null
        return Article(title, cleaned, url)
    }

    /** 本文らしい要素を選ぶ: article 要素を優先し、なければテキスト密度の高い div/section/main。 */
    private fun pickContentRoot(body: Element): Element {
        val article = body.selectFirst("article")
        if (article != null && article.text().length >= MIN_BODY_CHARS) return article
        val main = body.selectFirst("main")
        if (main != null && main.text().length >= MIN_BODY_CHARS) return main

        var best: Element? = null
        var bestScore = 0.0
        for (el in body.select("div, section")) {
            val textLength = el.text().length
            if (textLength < MIN_BODY_CHARS) continue
            val linkTextLength = el.select("a").sumOf { it.text().length }
            val score = textLength - linkTextLength * 1.5
            if (score > bestScore) {
                bestScore = score
                best = el
            }
        }
        return best ?: body
    }
}
