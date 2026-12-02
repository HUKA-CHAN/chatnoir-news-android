package to.chatnoir.news

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Google News の記事リンク（news.google.com/rss/articles/<id>）から
 * 配信元記事のURLを取り出す。
 *
 * Google News のリンクは配信元へリダイレクトせず、案内ページ（200）を返す。
 * 案内ページに埋め込まれた署名（data-n-a-sg / data-n-a-ts）を使い、
 * batchexecute API（Fbv4je / garturlreq）で配信元URLへ変換する。
 * 失敗したら null を返す（呼び出し側でフォールバックする）。
 * 通信は NetClient（フィルタ付きDNS）経由で行う。
 */
object GoogleNewsResolver {

    private const val BATCHEXECUTE_URL = "https://news.google.com/_/DotsSplashUi/data/batchexecute"

    private val ID_REGEX = Regex("""news\.google\.com/(?:rss/)?(?:articles|read)/([^/?#]+)""")
    private val SG_REGEX = Regex("""data-n-a-sg="([^"]+)"""")
    private val TS_REGEX = Regex("""data-n-a-ts="([^"]+)"""")

    fun isGoogleNewsUrl(url: String): Boolean = ID_REGEX.containsMatchIn(url)

    /** 配信元URLを返す。解決できなければ null。 */
    fun resolve(context: Context, googleUrl: String): String? {
        val id = ID_REGEX.find(googleUrl)?.groupValues?.get(1) ?: return null
        return try {
            val client = NetClient.get(context)
            val params = fetchParams(client, id) ?: return null
            batchexecute(client, id, params.first, params.second, params.third)
        } catch (e: Exception) {
            null
        }
    }

    /** 案内ページから (署名, タイムスタンプ, Cookie) を取る。リダイレクトは google 内だけ手動で追う。 */
    private fun fetchParams(client: OkHttpClient, id: String): Triple<String, String, String>? {
        val noRedirect = client.newBuilder().followRedirects(false).build()
        var current = "https://news.google.com/rss/articles/$id?hl=ja&gl=JP&ceid=JP:ja"
        var hops = 0
        while (hops < 3) {
            val request = Request.Builder().url(current).build()
            noRedirect.newCall(request).execute().use { response ->
                val code = response.code
                if (code in 300..399) {
                    val location = response.header("Location") ?: return null
                    val next = response.request.url.resolve(location) ?: return null
                    if (next.host != "news.google.com") return null
                    current = next.toString()
                    hops++
                } else {
                    if (code != 200) return null
                    val html = response.body?.string() ?: return null
                    val sg = SG_REGEX.find(html)?.groupValues?.get(1) ?: return null
                    val ts = TS_REGEX.find(html)?.groupValues?.get(1) ?: return null
                    val cookie = response.headers("Set-Cookie")
                        .mapNotNull { it.substringBefore(';').takeIf { c -> c.contains('=') } }
                        .joinToString("; ")
                    return Triple(sg, ts, cookie)
                }
            }
        }
        return null
    }

    private fun batchexecute(
        client: OkHttpClient,
        id: String,
        signature: String,
        timestamp: String,
        cookie: String
    ): String? {
        val contextInner = JSONArray().apply {
            put("X"); put("X")
            put(JSONArray().apply { put("X"); put("X") })
            put(JSONObject.NULL); put(JSONObject.NULL); put(1); put(1); put("US:en")
            put(JSONObject.NULL); put(1)
            put(JSONObject.NULL); put(JSONObject.NULL); put(JSONObject.NULL)
            put(JSONObject.NULL); put(JSONObject.NULL); put(0); put(1)
        }
        val context = JSONArray().apply {
            put(contextInner); put("X"); put("X"); put(1)
            put(JSONArray().apply { put(1); put(1); put(1) })
            put(1); put(1); put(JSONObject.NULL); put(0); put(0); put(JSONObject.NULL); put(0)
        }
        val inner = JSONArray().apply {
            put("garturlreq")
            put(context)
            put(id)
            val tsLong = timestamp.toLongOrNull()
            if (tsLong != null) put(tsLong) else put(timestamp)
            put(signature)
        }
        val envelope = JSONArray().apply {
            put("Fbv4je"); put(inner.toString()); put(JSONObject.NULL); put("0")
        }
        val bodyText = "f.req=" + URLEncoder.encode(
            JSONArray().apply { put(JSONArray().apply { put(envelope) }) }.toString(),
            "UTF-8"
        )

        val request = Request.Builder()
            .url(BATCHEXECUTE_URL)
            .post(bodyText.toRequestBody("application/x-www-form-urlencoded;charset=UTF-8".toMediaType()))
            .apply { if (cookie.isNotEmpty()) header("Cookie", cookie) }
            .build()
        client.newCall(request).execute().use { response ->
            if (response.code != 200) return null
            val text = response.body?.string() ?: return null
            return parseDecodedUrl(text)
        }
    }

    private fun parseDecodedUrl(text: String): String? {
        val start = text.indexOf("[[")
        if (start >= 0) {
            val jsonText = extractFirstJsonArray(text, start)
            if (jsonText != null) {
                try {
                    val rows = JSONArray(jsonText)
                    for (i in 0 until rows.length()) {
                        val row = rows.optJSONArray(i) ?: continue
                        if (row.optString(0) == "wrb.fr" || row.optString(1) == "Fbv4je") {
                            val payload = row.optString(2)
                            if (payload.isNotEmpty()) {
                                val arr = JSONArray(payload)
                                if (arr.optString(0) == "garturlres") {
                                    return arr.optString(1).takeIf { it.startsWith("http") }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    // フォールバックへ
                }
            }
        }
        // フォールバック: エスケープを戻してから正規表現で拾う
        val unescaped = text.replace("\\\"", "\"").replace("\\/", "/")
        return Regex("""garturlres","(https?://[^"]+)"""").find(unescaped)
            ?.groupValues?.get(1)
    }

    /** text の start 位置から始まる最初の JSON 配列を、括弧の対応を見て切り出す。 */
    private fun extractFirstJsonArray(text: String, start: Int): String? {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            if (inString) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inString = false
            } else {
                when (c) {
                    '"' -> inString = true
                    '[' -> depth++
                    ']' -> {
                        depth--
                        if (depth == 0) return text.substring(start, i + 1)
                    }
                }
            }
        }
        return null
    }
}
