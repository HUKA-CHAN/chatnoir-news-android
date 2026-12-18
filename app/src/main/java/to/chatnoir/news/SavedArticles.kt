package to.chatnoir.news

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 保存（ブックマーク）した記事。pureNews の保存記事機能を JSON ファイルで実装。 */
data class SavedArticle(
    val title: String,
    val link: String,
    val source: String,
    val pubDate: String,
    val savedAt: Long
) {
    fun toNewsItem() = NewsItem(title, link, pubDate, source)
}

/**
 * 保存記事と既読リンクの永続化（filesDir/saved_articles.json）。
 * Room は使わず既存の NewsCache と同じ JSON ファイル方式。
 * 読み書きは小さいファイルなので呼び出し側スレッドで同期実行してよい。
 */
object SavedArticles {

    private const val MAX_SAVED = 500
    private const val MAX_READ = 1000

    private fun file(context: Context) = File(context.filesDir, "saved_articles.json")

    @Synchronized
    fun list(context: Context): List<SavedArticle> = load(context).first

    @Synchronized
    fun isSaved(context: Context, link: String): Boolean =
        load(context).first.any { it.link == link }

    @Synchronized
    fun savedLinks(context: Context): Set<String> =
        load(context).first.map { it.link }.toSet()

    /** 保存状態を切り替え、切り替え後の状態（true=保存済み）を返す。 */
    @Synchronized
    fun toggle(context: Context, item: NewsItem): Boolean {
        val (saved, read) = load(context)
        val existing = saved.firstOrNull { it.link == item.link }
        val next = if (existing != null) {
            saved - existing
        } else {
            listOf(
                SavedArticle(
                    item.title, item.link, item.source, item.pubDate,
                    System.currentTimeMillis()
                )
            ) + saved
        }.take(MAX_SAVED)
        store(context, next, read)
        return existing == null
    }

    @Synchronized
    fun remove(context: Context, link: String) {
        val (saved, read) = load(context)
        store(context, saved.filterNot { it.link == link }, read)
    }

    @Synchronized
    fun readLinks(context: Context): Set<String> = load(context).second

    @Synchronized
    fun markRead(context: Context, link: String) {
        if (link.isBlank()) return
        val (saved, read) = load(context)
        if (link in read) return
        val next = (listOf(link) + read.toList()).take(MAX_READ).toSet()
        store(context, saved, next)
    }

    private fun load(context: Context): Pair<List<SavedArticle>, Set<String>> {
        return try {
            val f = file(context)
            if (!f.isFile) return emptyList<SavedArticle>() to emptySet()
            val root = JSONObject(f.readText(Charsets.UTF_8))
            val saved = mutableListOf<SavedArticle>()
            val array = root.optJSONArray("saved") ?: JSONArray()
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                val link = o.optString("link")
                val title = o.optString("title")
                if (link.isBlank() || title.isBlank()) continue
                saved.add(
                    SavedArticle(
                        title, link, o.optString("source"),
                        o.optString("pubDate"), o.optLong("savedAt")
                    )
                )
            }
            val read = mutableSetOf<String>()
            val readArray = root.optJSONArray("read") ?: JSONArray()
            for (i in 0 until readArray.length()) {
                readArray.optString(i).takeIf { it.isNotBlank() }?.let { read.add(it) }
            }
            saved to read
        } catch (e: Exception) {
            emptyList<SavedArticle>() to emptySet()
        }
    }

    private fun store(context: Context, saved: List<SavedArticle>, read: Set<String>) {
        try {
            val root = JSONObject().apply {
                put("saved", JSONArray().apply {
                    for (s in saved) put(JSONObject().apply {
                        put("title", s.title)
                        put("link", s.link)
                        put("source", s.source)
                        put("pubDate", s.pubDate)
                        put("savedAt", s.savedAt)
                    })
                })
                put("read", JSONArray().apply { for (r in read) put(r) })
            }
            file(context).writeText(root.toString(), Charsets.UTF_8)
        } catch (e: Exception) {
            // 保存失敗は無視（次回操作で再試行される）
        }
    }
}
