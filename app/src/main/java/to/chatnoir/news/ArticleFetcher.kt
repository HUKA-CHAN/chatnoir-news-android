package to.chatnoir.news

import android.content.Context
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.net.URI
import java.nio.charset.Charset

/** リーダー画面に表示する本文ブロック（段落テキストまたは画像URL）。 */
sealed class ArticleBlock {
    data class Text(val text: String) : ArticleBlock()
    data class Image(val url: String) : ArticleBlock()
}

data class Article(
    val title: String,
    val body: String,
    val resolvedUrl: String,
    val blocks: List<ArticleBlock> = emptyList(),
    /** 読了目安（分）。pureNews の readTimeMinutes 相当（450文字/分）。 */
    val readTimeMinutes: Int = 1
)

/**
 * ニュース記事のリンク先ページから本文テキストと画像を抽出する（ラジオ版 ArticleFetcher の移植）。
 * 取得は NetClient（フィルタ付きDNS）経由でHTMLを取り、jsoup で解析する。
 */
object ArticleFetcher {

    private const val MIN_BODY_CHARS = 100
    private const val MAX_IMAGES = 8

    /** 段落として採用する最小文字数（従来の <p> 判定と同じ）。 */
    private const val MIN_PARAGRAPH_CHARS = 30

    /** 見出しは短くても段落として残す。 */
    private const val MIN_HEADING_CHARS = 4

    /** フォールバック分割で段落として採用する最小文字数。 */
    private const val MIN_FALLBACK_PARAGRAPH_CHARS = 10

    /** 空行（段落の区切り）。 */
    private val BLANK_LINE = Regex("\n[ \t\u00A0\u3000]*\n")

    /** 段落内の空白列（改行含む）は半角スペース1つに畳む。 */
    private val WHITESPACE_RUN = Regex("[\\s\u00A0\u3000]+")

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
        // Yahoo!ニュース pickup は要約ページで、本文は /articles/ 側にある。
        // pickup ページHTML内の記事リンクを拾ってそちらを優先する（pureNews 方式）。
        // HTTPリダイレクトだけでは要約ページのままになる。
        if (url.contains("news.yahoo.co.jp/pickup/")) {
            resolveYahooPickup(context, url)?.let { candidates.add(it) }
            NetClient.resolveRedirect(context, url)?.let { candidates.add(it) }
        }
        candidates.add(url)
        for (candidate in candidates.distinct()) {
            val article = fetchFromUrl(context, candidate)
            if (article != null) return article
        }
        return null
    }

    private val YAHOO_ARTICLE_LINK = Regex("""https://news\.yahoo\.co\.jp/articles/[0-9a-fA-F]+""")

    /** pickup ページHTMLから /articles/ リンクを取り出す。 */
    private fun resolveYahooPickup(context: Context, pickupUrl: String): String? {
        return try {
            val html = String(NetClient.getBytes(context, pickupUrl, 512 * 1024), Charsets.UTF_8)
            YAHOO_ARTICLE_LINK.find(html)?.value
        } catch (_: Exception) {
            null
        }
    }

    /** ページの og:image を返す（サムネイル用）。取れなければ null。 */
    fun fetchOgImage(context: Context, pageUrl: String): String? {
        return try {
            val bytes = NetClient.getBytes(context, pageUrl, MAX_HTML_BYTES)
            val doc = parseHtml(bytes, pageUrl)
            doc.selectFirst("meta[property=og:image]")?.attr("abs:content")
                ?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            null
        }
    }

    private fun fetchFromUrl(context: Context, url: String): Article? {
        return try {
            val bytes = NetClient.getBytes(context, url, MAX_HTML_BYTES)
            val doc = parseHtml(bytes, url)
            extract(context, doc, url)
        } catch (e: Exception) {
            null
        }
    }

    /** 記事HTMLの取得上限（バイト）。 */
    private const val MAX_HTML_BYTES = 8 * 1024 * 1024

    /**
     * HTMLのバイト列をパースする。
     * 文字列化せずバイトストリームのまま jsoup に渡し、<meta charset> や BOM から
     * 文字コードを判定させる（Shift_JIS 等のページを UTF-8 で固定デコードすると
     * タイトル・本文が文字化けするため）。
     * 安全網: それでも U+FFFD（�）が異常に多い場合は Shift_JIS、次に EUC-JP で
     * 明示デコードして再パースし、� が最も少ない結果を採用する。
     */
    private fun parseHtml(bytes: ByteArray, baseUrl: String): Document {
        val doc = Jsoup.parse(ByteArrayInputStream(bytes), null, baseUrl)
        var best = doc
        var bestBad = replacementCharCount(doc)
        if (!isSuspicious(bestBad, doc)) return best
        for (charsetName in listOf("Shift_JIS", "EUC-JP")) {
            val alt = try {
                Jsoup.parse(String(bytes, Charset.forName(charsetName)), baseUrl)
            } catch (e: Exception) {
                continue
            }
            val bad = replacementCharCount(alt)
            if (bad < bestBad) {
                best = alt
                bestBad = bad
                if (bad == 0) break
            }
        }
        return best
    }

    /** 本文テキスト中の U+FFFD（�、デコード失敗の置換文字）の数。 */
    private fun replacementCharCount(doc: Document): Int {
        val text = doc.body()?.wholeText() ?: return 0
        return text.count { it == '\uFFFD' }
    }

    /** � が絶対数・割合の両面で異常に多いかどうか（誤デコードの疑い）。 */
    private fun isSuspicious(badCount: Int, doc: Document): Boolean {
        if (badCount < 10) return false
        val length = doc.body()?.wholeText()?.length ?: 0
        return length == 0 || badCount * 100 > length
    }

    private fun extract(context: Context, doc: Document, url: String): Article? {
        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: doc.title().trim()
        val ogImage = doc.selectFirst("meta[property=og:image]")?.attr("abs:content")
            ?.trim().orEmpty()
        // JSON-LD の articleBody（pureNews 統合）。script を消す前に拾う。
        val jsonLdParagraphs = extractJsonLdArticleBody(doc)
        // Yahoo!ニュース記事は本文が埋め込みJSONの paragraphs に入っている（pureNews 方式）
        val yahooParagraphs = if (url.contains("news.yahoo.co.jp/articles/")) {
            extractYahooJsonParagraphs(doc)
        } else {
            emptyList()
        }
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

        // 本文中の段落と画像を文書順に収集する。
        // ブロック要素（p・見出し・引用・リスト項目）ごとに独立した Text ブロックにし、
        // 要素内の <br><br> でも分割する。ブロック要素同士は絶対に結合しない。
        val paragraphs = mutableListOf<String>()
        val blockEls = root.select("p, h2, h3, h4, blockquote, li, img")
        val blockElSet = blockEls.toSet()
        for (el in blockEls) {
            if (el.tagName() == "img") {
                addImage(bestImageUrl(el))
                continue
            }
            // 他のブロック要素に内包される要素（引用中の p 等）は二重に数えない
            if (el.parents().any { it in blockElSet }) continue
            val minChars = if (el.tagName().startsWith("h")) {
                MIN_HEADING_CHARS
            } else {
                MIN_PARAGRAPH_CHARS
            }
            for (para in splitParagraphs(structuredText(el))) {
                if (para.length >= minChars && !isBoilerplate(para)) {
                    // 長い段落は日本語段落整形で読みやすく分割する（pureNews 統合）
                    for (piece in JapaneseParagraphFormatter.format(listOf(para))) {
                        paragraphs.add(piece)
                        blocks.add(ArticleBlock.Text(piece))
                    }
                }
            }
        }

        // ブロック要素から段落が取れなかった場合は、ルート全体を構造付きで
        // テキスト化して段落に分割する。本文が div 直下に <br> 区切りで
        // 書かれているページ（NHK 等）でも段落が潰れないようにするため。
        if (paragraphs.isEmpty()) {
            for (para in splitParagraphs(structuredText(root))) {
                if (para.length >= MIN_FALLBACK_PARAGRAPH_CHARS && !isBoilerplate(para)) {
                    for (piece in JapaneseParagraphFormatter.format(listOf(para))) {
                        paragraphs.add(piece)
                        blocks.add(ArticleBlock.Text(piece))
                    }
                }
            }
        }

        // DOM抽出が薄い場合は、JSON-LD / Yahoo埋め込みJSONのうち最も長いもので差し替える
        val domLength = paragraphs.sumOf { it.length }
        val bestJson = listOf(jsonLdParagraphs, yahooParagraphs)
            .maxByOrNull { it.sumOf { p -> p.length } } ?: emptyList()
        val jsonLdLength = bestJson.sumOf { it.length }
        if (jsonLdLength > domLength && jsonLdLength >= 80) {
            val formatted = JapaneseParagraphFormatter.format(bestJson)
            // 画像ブロックは残し、テキストだけ JSON-LD 由来へ置き換える
            val imageBlocks = blocks.filterIsInstance<ArticleBlock.Image>()
            blocks.clear()
            blocks.addAll(imageBlocks)
            paragraphs.clear()
            for (piece in formatted) {
                paragraphs.add(piece)
                blocks.add(ArticleBlock.Text(piece))
            }
        }

        // Yahoo!ニュースの2ページ目があれば本文を連結する（pureNews 統合）
        if (url.contains("news.yahoo.co.jp/articles/")) {
            appendYahooNextPage(context, doc, paragraphs, blocks)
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
        // それでも段落に分けられなかった場合は本文全体を1ブロックとして末尾に置く
        if (paragraphs.isEmpty()) {
            blocks.add(ArticleBlock.Text(cleaned))
        }
        val readTime = (cleaned.length / 450).coerceIn(1, 20)
        return Article(title, cleaned, url, blocks, readTime)
    }

    /**
     * Yahoo!ニュース記事ページの埋め込みJSONから "paragraphs":[{"text":"..."}] を拾う。
     * script内のJSON文字列を正規表現で走査し、JSONエスケープを戻して段落化する。
     */
    private fun extractYahooJsonParagraphs(doc: Document): List<String> {
        val scripts = doc.select("script").joinToString("\n") { it.data() }
        if (scripts.isEmpty()) return emptyList()
        val paragraphsMatch = Regex(""""paragraphs"\s*:\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL)
            .find(scripts) ?: return emptyList()
        val textRegex = Regex(""""text"\s*:\s*"((?:[^"\\]|\\.)*)"""")
        return textRegex.findAll(paragraphsMatch.groupValues[1])
            .map { unescapeJson(it.groupValues[1]).trim() }
            .filter { it.length >= MIN_FALLBACK_PARAGRAPH_CHARS && !isBoilerplate(it) }
            .distinct()
            .toList()
    }

    private fun unescapeJson(s: String): String {
        if (!s.contains('\\')) return s
        return try {
            JSONTokener("\"" + s + "\"").nextValue() as? String ?: s
        } catch (_: Exception) {
            s.replace("\\n", "\n").replace("\\/", "/").replace("\\\"", "\"")
        }
    }

    /** 定型文・会員誘導などのボイラープレート段落かどうか（pureNews 統合）。 */
    private fun isBoilerplate(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("cookie") ||
            lower.contains("javascript") ||
            lower.contains("all rights reserved") ||
            lower.contains("copyright ©") ||
            lower.contains("プライバシーポリシー") ||
            lower.contains("利用規約") ||
            lower.contains("会員登録") ||
            lower.contains("ログインすると") ||
            lower.contains("有料会員") ||
            lower.contains("関連記事") ||
            lower.contains("yahoo! japan id") ||
            lower.contains("あなたの閲覧履歴") ||
            lower.startsWith("pr:") ||
            lower.startsWith("【pr】")
    }

    /** JSON-LD（application/ld+json）の articleBody から段落を取り出す。 */
    private fun extractJsonLdArticleBody(doc: Document): List<String> {
        val bodies = mutableListOf<String>()
        for (script in doc.select("script[type=application/ld+json]")) {
            val raw = script.data().trim()
            if (raw.isEmpty()) continue
            try {
                collectArticleBody(JSONTokener(raw).nextValue(), bodies)
            } catch (e: Exception) {
                // 壊れたJSON-LDは無視
            }
        }
        val longest = bodies.maxByOrNull { it.length } ?: return emptyList()
        return longest.replace("\r\n", "\n").replace("\r", "\n")
            .split(Regex("""\n+"""))
            .map { it.trim() }
            .filter { it.length >= 10 && !isBoilerplate(it) }
    }

    private fun collectArticleBody(node: Any?, out: MutableList<String>) {
        when (node) {
            is JSONObject -> {
                val body = node.optString("articleBody").trim()
                if (body.length >= 40) out.add(body)
                node.optJSONArray("@graph")?.let { collectArticleBody(it, out) }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) collectArticleBody(node.opt(i), out)
            }
        }
    }

    /** Yahoo!ニュース記事の ?page=2 を取得して段落を末尾へ連結する。 */
    private fun appendYahooNextPage(
        context: Context,
        doc: Document,
        paragraphs: MutableList<String>,
        blocks: MutableList<ArticleBlock>
    ) {
        try {
            val nextUrl = doc.select("a[href]")
                .map { it.attr("abs:href") }
                .firstOrNull { it.contains("news.yahoo.co.jp/articles/") && it.contains("page=2") }
                ?: return
            val bytes = NetClient.getBytes(context, nextUrl, MAX_HTML_BYTES)
            val nextDoc = parseHtml(bytes, nextUrl)
            nextDoc.select("script, style, nav, header, footer, aside, form, iframe, noscript, svg, button")
                .remove()
            val root = pickContentRoot(nextDoc.body() ?: return)
            val seen = paragraphs.toSet()
            for (el in root.select("p, h2, h3, blockquote")) {
                for (para in splitParagraphs(structuredText(el))) {
                    if (para.length < MIN_PARAGRAPH_CHARS || isBoilerplate(para)) continue
                    for (piece in JapaneseParagraphFormatter.format(listOf(para))) {
                        if (piece !in seen && piece !in paragraphs) {
                            paragraphs.add(piece)
                            blocks.add(ArticleBlock.Text(piece))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            // 2ページ目が取れなくても1ページ目の本文で表示する
        }
    }

    /**
     * 要素内のテキストを、段落構造を保った形で取り出す。
     * <br> は改行に、ブロック要素の開始位置には空行マーカーに変換してから
     * wholeText で読む。これにより <br><br> 区切りや div 区切りの本文でも
     * 段落が潰れない（text() は改行情報を落として全文を1つに繋げてしまう）。
     */
    private fun structuredText(el: Element): String {
        val work = el.clone()
        work.select("br").forEach { it.replaceWith(TextNode("\n")) }
        work.select(
            "div, section, article, p, h1, h2, h3, h4, h5, h6, li, blockquote, figure, figcaption"
        ).forEach { it.prependText("\n\n") }
        return work.wholeText()
    }

    /**
     * 構造付きテキストを段落に分割する。空行で区切られた塊を1段落とし、
     * 段落内の空白列（改行含む）は半角スペースに畳む。空の段落は捨てる。
     */
    private fun splitParagraphs(raw: String): List<String> {
        val result = mutableListOf<String>()
        for (chunk in raw.split(BLANK_LINE)) {
            val para = chunk.replace(WHITESPACE_RUN, " ").trim()
            if (para.isNotEmpty()) result.add(para)
        }
        return result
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
