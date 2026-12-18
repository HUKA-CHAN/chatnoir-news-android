package to.chatnoir.news

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** DNS解決1件の記録（pureNews の DnsLogEntity 相当）。 */
data class DnsLogEntry(
    val host: String,
    val blocked: Boolean,
    val reason: String,
    val latencyMs: Long,
    val modeLabel: String,
    val timestamp: Long
)

/**
 * DNS解決・遮断ログの保存（filesDir/dns_log.json、最大 [MAX_ENTRIES] 件）。
 * NetClient のDNSラッパーと WebView の遮断から記録される。
 * 書き込みは専用スレッドで直列化し、通信スレッドを止めない。
 */
object DnsLogStore {

    private const val MAX_ENTRIES = 300

    private val writer = Executors.newSingleThreadExecutor()
    private val lock = Any()
    private var loaded = false
    private val entries = mutableListOf<DnsLogEntry>() // 新しい順

    private fun file(context: Context) = File(context.filesDir, "dns_log.json")

    private fun ensureLoaded(context: Context) {
        synchronized(lock) {
            if (loaded) return
            loaded = true
            try {
                val f = file(context)
                if (!f.isFile) return
                val array = JSONArray(f.readText(Charsets.UTF_8))
                for (i in 0 until array.length()) {
                    val o = array.optJSONObject(i) ?: continue
                    val host = o.optString("host")
                    if (host.isBlank()) continue
                    entries.add(
                        DnsLogEntry(
                            host, o.optBoolean("blocked"), o.optString("reason"),
                            o.optLong("latencyMs"), o.optString("mode"), o.optLong("ts")
                        )
                    )
                }
            } catch (e: Exception) {
                // 壊れたログは捨てる
            }
        }
    }

    fun record(
        context: Context,
        host: String,
        blocked: Boolean,
        reason: String,
        latencyMs: Long,
        modeLabel: String
    ) {
        if (host.isBlank()) return
        val appContext = context.applicationContext
        ensureLoaded(appContext)
        val entry = DnsLogEntry(
            host.lowercase(), blocked, reason, latencyMs, modeLabel,
            System.currentTimeMillis()
        )
        val snapshot: List<DnsLogEntry>
        synchronized(lock) {
            entries.add(0, entry)
            while (entries.size > MAX_ENTRIES) entries.removeAt(entries.lastIndex)
            snapshot = entries.toList()
        }
        writer.execute {
            try {
                val array = JSONArray()
                for (e in snapshot) array.put(JSONObject().apply {
                    put("host", e.host)
                    put("blocked", e.blocked)
                    put("reason", e.reason)
                    put("latencyMs", e.latencyMs)
                    put("mode", e.modeLabel)
                    put("ts", e.timestamp)
                })
                file(appContext).writeText(array.toString(), Charsets.UTF_8)
            } catch (e: Exception) {
                // ログ保存の失敗は無視
            }
        }
    }

    fun recent(context: Context): List<DnsLogEntry> {
        ensureLoaded(context.applicationContext)
        synchronized(lock) { return entries.toList() }
    }

    fun clear(context: Context) {
        val appContext = context.applicationContext
        ensureLoaded(appContext)
        synchronized(lock) { entries.clear() }
        writer.execute {
            try {
                file(appContext).delete()
            } catch (e: Exception) {
                // 無視
            }
        }
    }
}
