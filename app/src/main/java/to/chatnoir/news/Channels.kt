package to.chatnoir.news

import android.content.Context

/** RSSソース1件（表示名とURL）。 */
data class RssSource(val name: String, val url: String)

/**
 * チャンネル定義。url は主ソース（Google News）、extraSources は
 * pureNews から統合した追加ソース（Yahoo!ニュース／ライブドア／GIGAZINE等）。
 * 取得時は全ソースを統合し、重複排除して新しい順に並べる。
 */
data class Channel(
    val id: String,
    val name: String,
    val url: String,
    val extraSources: List<RssSource> = emptyList()
) {
    val sources: List<RssSource>
        get() = listOf(RssSource("", url)) + extraSources
}

/** チャンネル定義と、表示順・有効/無効の設定（SharedPreferencesに保存）。 */
object Channels {

    private fun section(topic: String) =
        "https://news.google.com/rss/headlines/section/topic/$topic?hl=ja&gl=JP&ceid=JP:ja"

    val ALL: List<Channel> = listOf(
        Channel(
            "top", "トップ", "https://news.google.com/rss?hl=ja&gl=JP&ceid=JP:ja",
            listOf(
                RssSource("Yahoo!ニュース", "https://news.yahoo.co.jp/rss/topics/top-picks.xml"),
                RssSource("ライブドアニュース", "https://news.livedoor.com/topics/rss/top.xml")
            )
        ),
        Channel(
            "nation", "国内", section("NATION"),
            listOf(
                RssSource("Yahoo! 国内", "https://news.yahoo.co.jp/rss/topics/domestic.xml"),
                RssSource("ライブドア 国内", "https://news.livedoor.com/topics/rss/dom.xml")
            )
        ),
        Channel(
            "world", "国際", section("WORLD"),
            listOf(
                RssSource("Yahoo! 国際", "https://news.yahoo.co.jp/rss/topics/world.xml"),
                RssSource("ライブドア 海外", "https://news.livedoor.com/topics/rss/int.xml")
            )
        ),
        Channel(
            "business", "経済", section("BUSINESS"),
            listOf(
                RssSource("Yahoo! 経済", "https://news.yahoo.co.jp/rss/topics/business.xml"),
                RssSource("ライブドア 経済", "https://news.livedoor.com/topics/rss/eco.xml")
            )
        ),
        Channel(
            "entertainment", "エンタメ", section("ENTERTAINMENT"),
            listOf(
                RssSource("Yahoo! エンタメ", "https://news.yahoo.co.jp/rss/topics/entertainment.xml"),
                RssSource("ライブドア エンタメ", "https://news.livedoor.com/topics/rss/ent.xml")
            )
        ),
        Channel(
            "sports", "スポーツ", section("SPORTS"),
            listOf(
                RssSource("Yahoo! スポーツ", "https://news.yahoo.co.jp/rss/topics/sports.xml"),
                RssSource("ライブドア スポーツ", "https://news.livedoor.com/topics/rss/spo.xml")
            )
        ),
        Channel(
            "technology", "テクノロジー", section("TECHNOLOGY"),
            listOf(
                RssSource("Yahoo! IT", "https://news.yahoo.co.jp/rss/topics/it.xml"),
                RssSource("GIGAZINE", "https://gigazine.net/news/rss_2.0/")
            )
        ),
        Channel(
            "science", "科学", section("SCIENCE"),
            listOf(
                RssSource("Yahoo! 科学", "https://news.yahoo.co.jp/rss/topics/science.xml")
            )
        ),
        Channel(
            "chiba", "千葉",
            "https://news.google.com/rss/search?q=%E5%8D%83%E8%91%89&hl=ja&gl=JP&ceid=JP:ja"
        )
    )

    data class Entry(val channel: Channel, val enabled: Boolean)

    /** 保存済みの順序・有効状態を反映した全チャンネル。 */
    fun loadState(context: Context): List<Entry> {
        val saved = Prefs.channelsState(context)
        if (saved.isNullOrBlank()) return ALL.map { Entry(it, true) }
        val byId = ALL.associateBy { it.id }
        val result = mutableListOf<Entry>()
        val seen = mutableSetOf<String>()
        for (part in saved.split(";")) {
            val kv = part.split(":")
            if (kv.size != 2) continue
            val channel = byId[kv[0]] ?: continue
            if (!seen.add(channel.id)) continue
            result.add(Entry(channel, kv[1] == "1"))
        }
        // 新規追加されたチャンネルは末尾に有効で足す
        for (channel in ALL) {
            if (channel.id !in seen) result.add(Entry(channel, true))
        }
        return result
    }

    fun saveState(context: Context, entries: List<Entry>) {
        val value = entries.joinToString(";") { "${it.channel.id}:${if (it.enabled) "1" else "0"}" }
        Prefs.setChannelsState(context, value)
    }

    /** タブに表示する有効なチャンネル（順序どおり）。 */
    fun visible(context: Context): List<Channel> =
        loadState(context).filter { it.enabled }.map { it.channel }
}
