package to.chatnoir.news

import android.content.Context

data class Channel(val id: String, val name: String, val url: String)

/** チャンネル定義と、表示順・有効/無効の設定（SharedPreferencesに保存）。 */
object Channels {

    private fun section(topic: String) =
        "https://news.google.com/rss/headlines/section/topic/$topic?hl=ja&gl=JP&ceid=JP:ja"

    val ALL: List<Channel> = listOf(
        Channel("top", "トップ", "https://news.google.com/rss?hl=ja&gl=JP&ceid=JP:ja"),
        Channel("nation", "国内", section("NATION")),
        Channel("world", "国際", section("WORLD")),
        Channel("business", "経済", section("BUSINESS")),
        Channel("entertainment", "エンタメ", section("ENTERTAINMENT")),
        Channel("sports", "スポーツ", section("SPORTS")),
        Channel("technology", "テクノロジー", section("TECHNOLOGY")),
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
