package to.chatnoir.news

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * 記事一覧と記事本文のディスクキャッシュ（filesDir/news_cache/）。
 * 一覧: チャンネルごとに JSON 1ファイル（保存時刻つき）。起動時はまずこれを表示し、
 * 裏で最新を取得して差し替える。
 * 本文: 記事リンクのハッシュをキーに JSON 1ファイル。新しい順に最大
 * [MAX_BODY_FILES] 件まで保持し、古いものは保存時に消す。
 * すべての読み書きは呼び出し側のバックグラウンドスレッドから行うこと。
 * 失敗しても例外は外に出さず null を返す（ネットワーク取得にフォールバックする）。
 */
object NewsCache {

    /** 保持する本文キャッシュの最大件数。 */
    private const val MAX_BODY_FILES = 200

    private fun cacheDir(context: Context): File {
        val dir = File(context.filesDir, "news_cache")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun listFile(context: Context, channelId: String): File =
        File(cacheDir(context), "list_$channelId.json")

    private fun bodyFile(context: Context, link: String): File =
        File(cacheDir(context), "body_${hash(link)}.json")

    // ---- 記事一覧 ----

    fun saveList(context: Context, channelId: String, items: List<NewsItem>) {
        try {
            val array = JSONArray()
            for (item in items) {
                array.put(JSONObject().apply {
                    put("title", item.title)
                    put("link", item.link)
                    put("pubDate", item.pubDate)
                    put("source", item.source)
                })
            }
            val root = JSONObject().apply {
                put("savedAt", System.currentTimeMillis())
                put("items", array)
            }
            listFile(context, channelId).writeText(root.toString(), Charsets.UTF_8)
        } catch (e: Exception) {
            // キャッシュ保存の失敗は無視
        }
    }

    fun loadList(context: Context, channelId: String): List<NewsItem>? {
        return try {
            val file = listFile(context, channelId)
            if (!file.isFile) return null
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val array = root.optJSONArray("items") ?: return null
            val items = mutableListOf<NewsItem>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val title = obj.optString("title")
                val link = obj.optString("link")
                if (title.isBlank() || link.isBlank()) continue
                items.add(NewsItem(title, link, obj.optString("pubDate"), obj.optString("source")))
            }
            items.ifEmpty { null }
        } catch (e: Exception) {
            null
        }
    }

    // ---- 記事本文 ----

    fun saveBody(context: Context, link: String, article: Article) {
        try {
            val blocks = JSONArray()
            for (block in article.blocks) {
                when (block) {
                    is ArticleBlock.Text -> blocks.put(JSONObject().apply {
                        put("type", "text")
                        put("text", block.text)
                    })
                    is ArticleBlock.Image -> blocks.put(JSONObject().apply {
                        put("type", "image")
                        put("url", block.url)
                    })
                }
            }
            val root = JSONObject().apply {
                put("savedAt", System.currentTimeMillis())
                put("title", article.title)
                put("body", article.body)
                put("resolvedUrl", article.resolvedUrl)
                put("readTimeMinutes", article.readTimeMinutes)
                put("blocks", blocks)
            }
            bodyFile(context, link).writeText(root.toString(), Charsets.UTF_8)
            pruneBodies(context)
        } catch (e: Exception) {
            // キャッシュ保存の失敗は無視
        }
    }

    fun loadBody(context: Context, link: String): Article? {
        return try {
            val file = bodyFile(context, link)
            if (!file.isFile) return null
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val blocks = mutableListOf<ArticleBlock>()
            val array = root.optJSONArray("blocks")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    when (obj.optString("type")) {
                        "text" -> blocks.add(ArticleBlock.Text(obj.optString("text")))
                        "image" -> blocks.add(ArticleBlock.Image(obj.optString("url")))
                    }
                }
            }
            val body = root.optString("body")
            if (body.isBlank() && blocks.isEmpty()) return null
            Article(
                title = root.optString("title"),
                body = body,
                resolvedUrl = root.optString("resolvedUrl").ifBlank { link },
                blocks = blocks,
                readTimeMinutes = root.optInt("readTimeMinutes", 1).coerceIn(1, 20)
            )
        } catch (e: Exception) {
            null
        }
    }

    /** 本文キャッシュは新しい順に [MAX_BODY_FILES] 件だけ残し、古いファイルを消す。 */
    private fun pruneBodies(context: Context) {
        try {
            val files = cacheDir(context).listFiles()
                ?.filter { it.isFile && it.name.startsWith("body_") }
                ?: return
            if (files.size <= MAX_BODY_FILES) return
            val newestFirst = files.sortedByDescending { it.lastModified() }
            for (file in newestFirst.drop(MAX_BODY_FILES)) {
                file.delete()
            }
        } catch (e: Exception) {
            // 失敗は無視
        }
    }

    /** 一覧・本文キャッシュをすべて消す（設定画面のキャッシュ削除用）。 */
    fun clearAll(context: Context) {
        try {
            cacheDir(context).listFiles()?.forEach { it.delete() }
        } catch (e: Exception) {
            // 失敗は無視
        }
    }

    private fun hash(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
