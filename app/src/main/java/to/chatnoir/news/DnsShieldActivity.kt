package to.chatnoir.news

import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * DNSシールド画面（pureNews の DnsShieldScreen 相当）。
 * 現在のDNSモード、解決・遮断の統計と最近のログ、任意ドメインのライブ検証。
 */
class DnsShieldActivity : AppCompatActivity() {

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var statsText: TextView
    private lateinit var logContainer: LinearLayout
    private lateinit var domainInput: EditText
    private lateinit var resultText: TextView
    private lateinit var testButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildLayout())
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        Ui.setTextSize(this, 16f)
        setTextColor(Ui.NAVY)
        typeface = AppFont.bold(this@DnsShieldActivity)
        setPadding(0, dp(20), 0, dp(6))
    }

    private fun buildLayout(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.roundedRect(this@DnsShieldActivity, Ui.CARD, 12, Ui.DIVIDER)
            setPadding(dp(20), dp(20), dp(20), dp(20))
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(12), dp(12), dp(12), dp(12)) }
        }
        column.addView(TextView(this).apply {
            text = "DNSシールド"
            Ui.setTextSize(this, 20f)
            setTextColor(Ui.NAVY)
            typeface = AppFont.bold(this@DnsShieldActivity)
        })
        statsText = TextView(this).apply {
            Ui.setTextSize(this, 14f)
            setTextColor(Ui.TEXT_MAIN)
            typeface = AppFont.regular(this@DnsShieldActivity)
            setPadding(0, dp(10), 0, 0)
            setLineSpacing(0f, 1.4f)
        }
        column.addView(statsText)

        column.addView(sectionTitle("ライブDNSブロック検証"))
        column.addView(TextView(this).apply {
            text = "任意のドメインを現在のDNS設定で解決し、遮断されるか確認できます。"
            Ui.setTextSize(this, 13f)
            setTextColor(Ui.TEXT_SUB)
            typeface = AppFont.regular(this@DnsShieldActivity)
        })
        val samples = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        for (sample in listOf("doubleclick.net", "pagead2.googlesyndication.com", "www.nhk.or.jp")) {
            samples.addView(Button(this).apply {
                text = sample.substringBefore('.')
                Ui.setTextSize(this, 12f)
                typeface = AppFont.regular(this@DnsShieldActivity)
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { setMargins(dp(2), 0, dp(2), 0) }
                setOnClickListener {
                    domainInput.setText(sample)
                    runTest(sample)
                }
            })
        }
        column.addView(samples)
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        domainInput = EditText(this).apply {
            setText("pagead2.googlesyndication.com")
            hint = "ドメイン名"
            Ui.setTextSize(this, 14f)
            typeface = AppFont.regular(this@DnsShieldActivity)
            setSingleLine(true)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        testButton = Button(this).apply {
            text = "検証"
            Ui.setTextSize(this, 14f)
            typeface = AppFont.bold(this@DnsShieldActivity)
            setTextColor(Color.WHITE)
            background = Ui.roundedRect(this@DnsShieldActivity, Ui.NAVY, 8)
            setOnClickListener {
                val domain = domainInput.text.toString().trim()
                if (domain.isNotEmpty()) runTest(domain)
            }
        }
        inputRow.addView(domainInput)
        inputRow.addView(testButton)
        column.addView(inputRow)
        resultText = TextView(this).apply {
            Ui.setTextSize(this, 14f)
            setTextColor(Ui.TEXT_MAIN)
            typeface = AppFont.regular(this@DnsShieldActivity)
            setPadding(0, dp(10), 0, 0)
            setLineSpacing(0f, 1.4f)
            visibility = View.GONE
        }
        column.addView(resultText)

        val logHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(sectionTitle("最近のDNS解決・遮断ログ").apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Button(this@DnsShieldActivity).apply {
                text = "クリア"
                Ui.setTextSize(this, 13f)
                typeface = AppFont.regular(this@DnsShieldActivity)
                setOnClickListener {
                    DnsLogStore.clear(this@DnsShieldActivity)
                    refresh()
                }
            })
        }
        column.addView(logHeader)
        logContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(logContainer)

        return ScrollView(this).apply {
            setBackgroundColor(Ui.BACKGROUND)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            addView(column)
        }
    }

    private fun refresh() {
        val mode = Prefs.dnsMode(this)
        val logs = DnsLogStore.recent(this)
        val blocked = logs.count { it.blocked }
        val avg = logs.filter { it.latencyMs > 0 }
            .map { it.latencyMs }.average().takeIf { !it.isNaN() }
        statsText.text = buildString {
            append("現在のモード: ${mode.label}\n")
            mode.dohUrl?.let { append("$it\n") }
            append("記録済みクエリ: ${logs.size}件　遮断: ${blocked}件")
            if (avg != null) append("　平均応答: ${avg.toInt()}ms")
        }
        logContainer.removeAllViews()
        if (logs.isEmpty()) {
            logContainer.addView(TextView(this).apply {
                text = "ニュース記事やWeb表示を開くと、名前解決・広告遮断のログがここに記録されます。"
                Ui.setTextSize(this, 13f)
                setTextColor(Ui.TEXT_SUB)
                typeface = AppFont.regular(this@DnsShieldActivity)
            })
            return
        }
        val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.JAPAN)
        for (entry in logs.take(100)) {
            logContainer.addView(TextView(this).apply {
                text = "${timeFormat.format(Date(entry.timestamp))}　" +
                    (if (entry.blocked) "遮断" else "許可") +
                    "　${entry.host}（${entry.reason}・${entry.latencyMs}ms）"
                Ui.setTextSize(this, 12f)
                setTextColor(if (entry.blocked) Ui.ACCENT else Ui.TEXT_SUB)
                typeface = AppFont.regular(this@DnsShieldActivity)
                setPadding(0, dp(3), 0, dp(3))
            })
        }
    }

    private fun runTest(domain: String) {
        testButton.isEnabled = false
        resultText.visibility = View.VISIBLE
        resultText.text = "$domain を検証中…"
        executor.execute {
            val result = NetClient.lookupHost(this, domain)
            mainHandler.post {
                testButton.isEnabled = true
                resultText.text = if (result == null) {
                    "$domain — 解決できませんでした（遮断または通信エラー）"
                } else {
                    val (ips, blocked, latencyMs) = result
                    "$domain — ${if (blocked) "遮断 (BLOCKED)" else "許可 (ALLOWED)"}\n" +
                        "応答IP: ${ips.joinToString(", ").ifEmpty { "なし" }}・${latencyMs}ms"
                }
                refresh()
            }
        }
    }
}
