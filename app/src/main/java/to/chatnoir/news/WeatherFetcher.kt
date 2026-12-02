package to.chatnoir.news

import android.content.Context
import org.json.JSONObject
import java.util.Locale

data class HourEntry(val label: String, val temp: Double, val precipProb: Int?)

data class Weather(
    val condition: String,
    val temp: Double,
    val high: Double,
    val low: Double,
    val precipProbMax: Int?,
    val hours: List<HourEntry>
)

/** Open-Meteo（APIキー不要）から当日の天気を取得する。 */
object WeatherFetcher {

    fun fetch(context: Context, lat: Double, lon: Double): Weather? {
        val url = "https://api.open-meteo.com/v1/forecast" +
            "?latitude=$lat&longitude=$lon" +
            "&current=temperature_2m,weather_code" +
            "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
            "&hourly=temperature_2m,precipitation_probability" +
            "&timezone=auto&forecast_days=1"
        return try {
            val json = JSONObject(NetClient.getText(context, url))
            val current = json.getJSONObject("current")
            val daily = json.getJSONObject("daily")
            val hourly = json.getJSONObject("hourly")
            val times = hourly.getJSONArray("time")
            val temps = hourly.getJSONArray("temperature_2m")
            val probs = hourly.optJSONArray("precipitation_probability")

            // 現在時刻に最も近い時間帯から6時間分を切り出す
            val currentTime = current.optString("time", "")
            var start = 0
            for (i in 0 until times.length()) {
                if (times.optString(i) <= currentTime) start = i
            }
            val hours = mutableListOf<HourEntry>()
            for (i in start until minOf(start + 6, times.length())) {
                val time = times.optString(i)
                val hour = time.substringAfter('T').substringBefore(':')
                val prob = if (probs != null && !probs.isNull(i)) probs.optInt(i) else null
                hours.add(HourEntry("${hour.toIntOrNull() ?: 0}時", temps.optDouble(i, Double.NaN), prob))
            }

            Weather(
                condition = weatherLabel(current.optInt("weather_code", -1)),
                temp = current.optDouble("temperature_2m", Double.NaN),
                high = daily.getJSONArray("temperature_2m_max").optDouble(0, Double.NaN),
                low = daily.getJSONArray("temperature_2m_min").optDouble(0, Double.NaN),
                precipProbMax = daily.optJSONArray("precipitation_probability_max")
                    ?.takeIf { !it.isNull(0) }?.optInt(0),
                hours = hours
            )
        } catch (e: Exception) {
            null
        }
    }

    /** WMO weather code を日本語ラベルにする。 */
    fun weatherLabel(code: Int): String = when (code) {
        0 -> "快晴"
        1 -> "晴れ"
        2 -> "晴れ時々曇り"
        3 -> "曇り"
        45, 48 -> "霧"
        51, 53, 55 -> "霧雨"
        56, 57 -> "着氷性の霧雨"
        61 -> "弱い雨"
        63 -> "雨"
        65 -> "強い雨"
        66, 67 -> "着氷性の雨"
        71 -> "弱い雪"
        73 -> "雪"
        75 -> "強い雪"
        77 -> "霧雪"
        80 -> "弱いにわか雨"
        81 -> "にわか雨"
        82 -> "激しいにわか雨"
        85, 86 -> "にわか雪"
        95 -> "雷雨"
        96, 99 -> "雷雨（雹）"
        else -> "不明"
    }

    fun formatTemp(value: Double): String =
        if (value.isNaN()) "--" else String.format(Locale.JAPAN, "%.0f", value)
}
