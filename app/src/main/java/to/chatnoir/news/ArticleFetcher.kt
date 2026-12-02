package to.chatnoir.news

import android.content.Context
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI

/** リーダー画面に表示する本文ブロック（段落テキストまたは画像URL）。 */
sealed class ArticleBlock {
    data class Text(val text: String) : ArticleBlock()
    data class Image(val url: String) : ArticleBlock()
}

data class Article(
    val title: String,
    val body: String,
    val resolvedUrl: String,
    val blocks: List<ArticleBlock> = emptyList()
)

/**
 * ニュース記事のリンク先ページから本文テキストと画像を抽出する（ラジオ版 ArticleFetcher の移植）。
 * 取得は NetClient（フィルタ付きDNS）経由でHTMLを取り、jsoup で解析する。
 */
object ArticleFetcher {

    private const val MIN_BODY_CHARS = 100
    private const val MAX_IMAGES = 8

    /** アイコン・ロゴ等のゴミ画像とみなすURLキーワード。 */
    private val IMAGE_JUNK_KEYWORDS = listOf(
        "icon", "logo", "avatar", "sprite", "blank", "pixel", "emoji"
    )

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
        val ogImage = doc.selectFirst("meta[property=og:image]")?.attr("abs:content")
            ?.trim().orEmpty()
        doc.select("script, style, nav, header, footer, aside, form, iframe, noscript, svg, button").remove()
        val root = pickContentRoot(doc.body() ?: return null)

        val blocks = mutableListOf<ArticleBlock>()
        val seenImageKeys = LinkedHashSet<String>()
        var imageCount = 0

        fun addImage(candidate: String?) {
            if (imageCount >= MAX_IMAGES) return
            val imgUrl = candidate?.trim().orEmpty()
            if (!isUsableImageUrl(imgUrl)) return
            // 正規化キーで重複判定する（og:image と本文中の同一写真のサイズ違いURLを同一視する）
            if (!seenImageKeys.add(normalizedImageKey(imgUrl))) return
            blocks.add(ArticleBlock.Image(imgUrl))
            imageCount++
        }

        // 先頭にリード画像（og:image）
        if (ogImage.isNotEmpty()) addImage(ogImage)

        // 本文中の段落と画像を文書順に収集する
        val paragraphs = mutableListOf<String>()
        for (el in root.select("p, img")) {
            if (el.tagName() == "img") {
                addImage(bestImageUrl(el))
            } else {
                val t = el.text().trim()
                if (t.length >= 30) {
                    paragraphs.add(t)
                    blocks.add(ArticleBlock.Text(t))
                }
            }
        }

        val text = if (paragraphs.isNotEmpty()) {
            paragraphs.joinToString("\n\n")
        } else {
            root.text().trim()
        }
        val cleaned = text.replace("[ \t]+".toRegex(), " ")
            .replace("\n{3,}".toRegex(), "\n\n")
            .trim()
        if (cleaned.length < MIN_BODY_CHARS) return null
        // 段落が取れなかった場合は本文全体を1ブロックとして末尾に置く
        if (paragraphs.isEmpty()) {
            blocks.add(ArticleBlock.Text(cleaned))
        }
        return Article(title, cleaned, url, blocks)
    }

    /**
     * img 要素から実画像のURLを選ぶ。
     * プレースホルダ（data: や小さい src）のことが多いため、遅延読み込み用属性を優先する。
     */
    private fun bestImageUrl(img: Element): String? {
        // 明示された幅が小さいものはアイコン等とみなす
        val width = img.attr("width").trim().toIntOrNull()
        if (width != null && width < 200) return null
        for (attr in listOf("abs:data-src", "abs:data-original", "abs:data-lazy-src")) {
            val v = img.attr(attr).trim()
            if (v.startsWith("http")) return v
        }
        srcsetLargest(img.attr("srcset"), img.baseUri())?.let { return it }
        val src = img.attr("abs:src").trim()
        if (src.startsWith("http")) return src
        return null
    }

    /** srcset から最も大きい候補（w 記述子優先、次に x 記述子）のURLを返す。 */
    private fun srcsetLargest(srcset: String, baseUri: String): String? {
        if (srcset.isBlank()) return null
        var bestUrl: String? = null
        var bestScore = -1.0
        for (part in srcset.split(",")) {
            val tokens = part.trim().split("\\s+".toRegex()).filter { it.isNotEmpty() }
            if (tokens.isEmpty()) continue
            val candidate = tokens[0]
            val descriptor = tokens.getOrNull(1).orEmpty()
            val score = when {
                descriptor.endsWith("w") -> descriptor.dropLast(1).toDoubleOrNull() ?: 0.0
                descriptor.endsWith("x") -> (descriptor.dropLast(1).toDoubleOrNull() ?: 0.0) * 1000
                else -> 0.0
            }
            if (score > bestScore) {
                bestScore = score
                bestUrl = candidate
            }
        }
        val chosen = bestUrl ?: return null
        if (chosen.startsWith("http")) return chosen
        return try {
            URI(baseUri).resolve(chosen).toString()
        } catch (e: Exception) {
            null
        }
    }

    /** パス中のサイズ専用セグメント（例: /w800/、/s800/、/800x600/）。 */
    private val SIZE_PATH_SEGMENT = Regex("^(w|h|s)\\d{2,4}$|^\\d{2,4}x\\d{2,4}$")

    /** ファイル名末尾のサイズ・バリアント接尾辞（例: -1024x768、_w800、-scaled、_thumb）。 */
    private val SIZE_FILE_SUFFIX =
        Regex("([-_](w|h|s)?\\d{2,4}(x\\d{2,4})?|[-_](scaled|thumb|thumbnail))$")

    /**
     * 画像URLの重複判定用キーを返す。
     * クエリ文字列とフラグメントを除去し、パス中のサイズ専用セグメントと
     * ファイル名末尾のサイズ接尾辞を取り除いたうえで、
     * スキーム＋ホスト＋パスを小文字化して比較キーとする。
     * これにより og:image（リード画像）と本文中の同一写真が、
     * サイズ違いのURLでも同一と判定される。最初に現れた方（リード画像）が残る。
     */
    private fun normalizedImageKey(url: String): String {
        val uri = try {
            URI(url)
        } catch (e: Exception) {
            return url.lowercase()
        }
        val scheme = (uri.scheme ?: "https").lowercase()
        val host = (uri.host ?: "").lowercase()
        val port = if (uri.port > 0 && uri.port != 80 && uri.port != 443) ":${uri.port}" else ""
        val segments = (uri.path ?: "").split('/')
            .filter { it.isNotEmpty() }
            .filterNot { SIZE_PATH_SEGMENT.matches(it) }
            .toMutableList()
        if (segments.isNotEmpty()) {
            val last = segments.last()
            val dot = last.lastIndexOf('.')
            val stem = if (dot > 0) last.substring(0, dot) else last
            val ext = if (dot > 0) last.substring(dot) else ""
            var normalized = stem
            var guard = 0
            while (guard++ < 3) {
                val stripped = normalized.replace(SIZE_FILE_SUFFIX, "")
                if (stripped == normalized || stripped.isEmpty()) break
                normalized = stripped
            }
            segments[segments.lastIndex] = normalized + ext
        }
        return "$scheme://$host$port/" + segments.joinToString("/").lowercase()
    }

    /** 広告・トラッカー配信元やアイコン等のゴミ画像を除外する。 */
    private fun isUsableImageUrl(url: String): Boolean {
        if (url.isEmpty()) return false
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false
        val host = try {
            URI(url).host?.lowercase()
        } catch (e: Exception) {
            null
        } ?: return false
        if (AdBlock.isBlockedHost(host)) return false
        val lower = url.lowercase()
        if (IMAGE_JUNK_KEYWORDS.any { lower.contains(it) }) return false
        return true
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
