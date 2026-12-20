package to.chatnoir.news

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * AIお好みパーソナルラジオ（chatnoir-radio-android からの統合）。
 * 読み上げるニュースは CHATNOIRニュースと同じソース:
 * 有効なチャンネルを [RssFetcher]（複数RSSソース統合・PR除外）で取得し、
 * 失敗時は [NewsCache] の一覧キャッシュにフォールバックする。
 * 本文もリーダーと同じ [ArticleFetcher]＋本文キャッシュを使う。
 * 台本はローカルLLM（[LlmSummarizer]）の2人掛け合い、音声は edge-tts 互換
 * （[EdgeTts]、ダイチ=Keita／アカリ=Nanami）で、失敗時は端末TTSに代替する。
 */
class RadioActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var nowPlayingText: TextView
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var toggleButton: Button
    private lateinit var voiceSwitch: Switch
    private lateinit var bgmSwitch: Switch

    private var engine: RadioEngine? = null
    private var llm: LlmSummarizer? = null
    private var edgeTts: EdgeTts? = null
    private var programJob: Job? = null
    private var programRunning = false

    /**
     * 番組セッション番号（メインスレッドでのみ触る）。開始・停止のたびに進める。
     * LLM生成などのブロッキング処理はキャンセルで即座には止まらないため、
     * 処理から戻った時点でセッションが変わっていたら、古い番組の結果を
     * 画面表示や再生キューへ反映しない（停止直後の再開でも混ざらない）。
     */
    private var programSession = 0

    companion object {
        /** 1チャンネルから拾う記事数と番組全体の上限（ラジオ版と同じ）。全記事LLM台本を試み、失敗時はテンプレートで紹介する。 */
        private const val ITEMS_PER_CHANNEL = 2
        private const val MAX_ITEMS = 14

        private const val PREFS_NAME = "radio_prefs"
        private const val KEY_USE_NEURAL_VOICE = "use_neural_voice"
        private const val KEY_USE_BGM = "use_bgm"
    }

    /** AI音声を使うかどうか（オフなら軽い端末TTS）。初期値はオン。 */
    private fun useNeuralVoice(): Boolean =
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_USE_NEURAL_VOICE, true)

    /** トーク中にBGMを流すかどうか。初期値はオン。 */
    private fun useBgm(): Boolean =
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_USE_BGM, true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildLayout())
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        toggleButton.setOnClickListener {
            if (programRunning) stopProgram() else startProgram()
        }
        voiceSwitch.isChecked = useNeuralVoice()
        voiceSwitch.setOnCheckedChangeListener { _, checked ->
            getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_USE_NEURAL_VOICE, checked)
                .apply()
            if (programRunning) appendLog("音声の設定は次回の再生から反映されます")
        }
        bgmSwitch.isChecked = useBgm()
        bgmSwitch.setOnCheckedChangeListener { _, checked ->
            getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_USE_BGM, checked)
                .apply()
            engine?.applyBgmEnabled(checked)
        }

        llm = LlmSummarizer(this)
        edgeTts = EdgeTts()

        statusText.text = "音声合成を準備しています…"
        val radio = RadioEngine(
            context = this,
            onStatus = { msg ->
                runOnUiThread {
                    statusText.text = msg
                    if (msg == "再生が終わりました") {
                        programRunning = false
                        toggleButton.text = "再生する"
                    }
                }
            },
            onPlaySegment = { index, seg, _ ->
                runOnUiThread {
                    val who = if (seg.speaker == ScriptBuilder.HOST_F) "アカリ" else "ダイチ"
                    nowPlayingText.text = "▶ ${index + 1} [$who] ${seg.text}"
                    appendLog("[$who] ${seg.text}")
                }
            },
            onLog = { msg -> runOnUiThread { appendLog(msg) } }
        )
        engine = radio
        radio.applyBgmEnabled(useBgm())
        radio.initTts { ok ->
            runOnUiThread {
                if (!ok) appendLog("端末TTSは使えません（AI音声を試します）")
                // ラジオ画面を開いたら自動で番組を始める（ラジオ版のコンセプト）
                startProgram()
            }
        }
    }

    private fun dp(value: Int): Int = Ui.dp(this, value)

    private fun buildLayout(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BACKGROUND)
        }
        // ヘッダー（メイン画面と同じ濃紺バー）
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.NAVY)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addView(TextView(this@RadioActivity).apply {
                text = "AIお好みパーソナルラジオ"
                Ui.setTextSize(this, 20f)
                setTextColor(Color.WHITE)
                typeface = AppFont.bold(this@RadioActivity)
            })
            addView(TextView(this@RadioActivity).apply {
                text = "ダイチとアカリが、CHATNOIRニュースの新着を読み上げます"
                Ui.setTextSize(this, 13f)
                setTextColor(Ui.TEXT_ON_NAVY_SUB)
                typeface = AppFont.regular(this@RadioActivity)
                setPadding(0, dp(4), 0, 0)
            })
        })

        statusText = TextView(this).apply {
            Ui.setTextSize(this, 14f)
            setTextColor(Ui.TEXT_SUB)
            typeface = AppFont.regular(this@RadioActivity)
            setPadding(dp(16), dp(12), dp(16), dp(4))
        }
        root.addView(statusText)

        nowPlayingText = TextView(this).apply {
            Ui.setTextSize(this, 16f)
            setTextColor(Ui.TEXT_MAIN)
            typeface = AppFont.bold(this@RadioActivity)
            background = Ui.roundedRect(this@RadioActivity, Ui.CARD, 12)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(12), dp(8), dp(12), dp(8)) }
        }
        root.addView(nowPlayingText)

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(4))
        }
        toggleButton = Button(this).apply {
            text = "停止する"
            Ui.setTextSize(this, 15f)
            typeface = AppFont.bold(this@RadioActivity)
            setTextColor(Color.WHITE)
            background = Ui.roundedRect(this@RadioActivity, Ui.ACCENT, 10)
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        controls.addView(toggleButton)
        voiceSwitch = Switch(this).apply {
            text = "AI音声を使う"
            Ui.setTextSize(this, 14f)
            typeface = AppFont.regular(this@RadioActivity)
            Ui.styleControl(this)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(16), 0, 0, 0) }
        }
        controls.addView(voiceSwitch)
        bgmSwitch = Switch(this).apply {
            text = "BGM"
            Ui.setTextSize(this, 14f)
            typeface = AppFont.regular(this@RadioActivity)
            Ui.styleControl(this)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(16), 0, 0, 0) }
        }
        controls.addView(bgmSwitch)
        root.addView(controls)

        logText = TextView(this).apply {
            Ui.setTextSize(this, 13f)
            setTextColor(Ui.TEXT_SUB)
            typeface = AppFont.regular(this@RadioActivity)
            setPadding(dp(16), dp(8), dp(16), dp(16))
        }
        logScroll = ScrollView(this).apply {
            addView(logText)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(logScroll)
        return root
    }

    /**
     * CHATNOIRニュースの有効チャンネルから読み上げ対象を集める。
     * 取得はチャンネルごとに並行し、失敗したチャンネルは一覧キャッシュで代替する。
     */
    private suspend fun fetchRadioItems(): List<RadioItem> {
        val channels = Channels.visible(this)
        val perChannel = withContext(Dispatchers.IO) {
            channels.map { channel ->
                async {
                    val items = try {
                        RssFetcher.fetch(this@RadioActivity, channel).also {
                            NewsCache.saveList(this@RadioActivity, channel.id, it)
                        }
                    } catch (e: Exception) {
                        NewsCache.loadList(this@RadioActivity, channel.id) ?: emptyList()
                    }
                    channel to items
                }
            }.awaitAll()
        }
        val result = mutableListOf<RadioItem>()
        val seenLinks = mutableSetOf<String>()
        val seenTitles = mutableListOf<String>()
        for ((channel, items) in perChannel) {
            if (result.size >= MAX_ITEMS) break
            var taken = 0
            for (item in items) {
                if (taken >= ITEMS_PER_CHANNEL || result.size >= MAX_ITEMS) break
                // トップとカテゴリで同じ記事が重複することがある。
                // リンク・見出しの完全一致だけでなく、媒体名サフィックスや
                // 表記ゆれを吸収した類似判定でも弾く（先に出た方を残す）。
                if (TitleDedup.isDuplicate(item.title, seenTitles)) continue
                if (!seenLinks.add(item.link)) continue
                seenTitles.add(item.title)
                result.add(RadioItem(channel.name, item))
                taken++
            }
        }
        return result
    }

    /** 本文テキストを取る。本文キャッシュ優先、なければリーダーと同じ抽出で取得して保存する。 */
    private suspend fun fetchBodyText(item: RadioItem): String? = withContext(Dispatchers.IO) {
        // リーダーと同じく、要約ページ等で薄く取れた古いキャッシュは取り直す。
        // 薄い本文のままだと台本が端折れてしまうため。
        val cached = NewsCache.loadBody(this@RadioActivity, item.news.link)
        val article = if (cached != null && cached.body.length >= 500) {
            cached
        } else {
            val fetched = ArticleFetcher.fetchArticle(this@RadioActivity, item.news.link)
            if (fetched != null && (cached == null || fetched.body.length > cached.body.length)) {
                NewsCache.saveBody(this@RadioActivity, item.news.link, fetched)
                fetched
            } else {
                cached ?: fetched
            }
        }
        article?.body?.takeIf { it.isNotBlank() }
    }

    private fun startProgram() {
        val radio = engine ?: return
        val summarizer = llm ?: return
        val edge = edgeTts ?: return
        if (programRunning) return
        programRunning = true
        val session = ++programSession
        val llmSession = summarizer.newSession()
        toggleButton.text = "停止する"
        logText.text = ""
        nowPlayingText.text = ""

        programJob = lifecycleScope.launch {
            // 初回だけAIモデル（約906MB）をダウンロードする
            var modelReady = summarizer.isModelReady()
            if (!modelReady) {
                statusText.text = "AIモデルをダウンロードしています（初回のみ・約1GB）…"
                modelReady = summarizer.downloadModel { percent ->
                    statusText.text = "AIモデルをダウンロードしています（初回のみ・約1GB）… $percent%"
                }
                if (!modelReady) {
                    appendLog(
                        "AIモデルのダウンロードに失敗したため、見出し紹介モードで放送します" +
                            (summarizer.lastError?.let { "（$it）" } ?: "")
                    )
                }
            }
            if (session != programSession) return@launch

            if (useNeuralVoice()) {
                radio.setEdgeTts(edge)
                appendLog("音声: AI音声（edge-tts Nanami／Keita）")
            } else {
                appendLog("音声: 端末TTS（軽量モード）")
            }

            // オープニングは先に流し、裏でニュース取得とLLM初期化を進める
            radio.begin()
            radio.enqueue(ScriptBuilder.opening())
            statusText.text = "ニュースを取得しています…"

            val itemsDeferred = async { fetchRadioItems() }
            val llmDeferred = async {
                if (modelReady) {
                    statusText.text = "AIを準備しています…"
                    summarizer.initialize()
                } else {
                    false
                }
            }
            val items = itemsDeferred.await()
            val llmReady = llmDeferred.await()
            if (session != programSession) return@launch
            val llmState = if (llmReady) {
                "有効・${summarizer.backendName ?: "?"}バックエンド"
            } else {
                "無効"
            }
            appendLog("ニュース ${items.size} 件を取得（AI要約: $llmState）")
            if (llmReady && summarizer.lastError != null) {
                appendLog(summarizer.lastError!!)
            }

            if (items.isEmpty()) {
                radio.enqueue(ScriptBuilder.emptyNotice())
                radio.finish()
                programRunning = false
                toggleButton.text = "再生する"
                return@launch
            }

            statusText.text = "再生中"
            var currentChannel: String? = null
            var reactionIndex = 0
            for ((itemIndex, item) in items.withIndex()) {
                if (session != programSession) return@launch
                if (item.channelName != currentChannel) {
                    val firstChannel = currentChannel == null
                    currentChannel = item.channelName
                    radio.enqueue(
                        listOf(
                            ScriptBuilder.themeIntro(item.channelName, firstChannel)
                                .copy(bgmChannel = item.channelName)
                        )
                    )
                }
                var segments: List<Segment>? = null
                if (llmReady) {
                    // 生成が再生に追いつかない間も、進捗が分かるよう全件数に対する位置を表示する
                    statusText.text = "再生中（記事を要約しています ${itemIndex + 1}/${items.size} 本目…）"
                    val body = fetchBodyText(item)
                    if (session != programSession) return@launch
                    if (body != null) {
                        segments = summarizer.generateDialogue(item, body, llmSession)
                        // 生成はブロッキングで即座には止まらないため、
                        // 停止・再開済みなら古い番組の台本を反映しない
                        if (session != programSession) return@launch
                        if (segments != null) {
                            appendLog("AI台本: 『${item.news.title}』")
                        } else {
                            appendLog(
                                "AI台本生成できず: 『${item.news.title.take(24)}』 " +
                                    (summarizer.lastError ?: "")
                            )
                        }
                    } else {
                        appendLog("本文取得できず: 『${item.news.title.take(24)}』")
                    }
                    statusText.text = "再生中"
                }
                radio.enqueue(segments ?: ScriptBuilder.forItem(item, reactionIndex))
                reactionIndex++
            }
            if (session != programSession) return@launch
            radio.enqueue(ScriptBuilder.closing())
            radio.finish()
        }
    }

    private fun stopProgram() {
        // セッションを進めて、ブロッキング処理中の古い番組が
        // 戻ってきても画面・再生キューへ反映されないようにする。
        // ここでは待たずにすぐ返り、画面操作と再開を可能にする。
        programSession++
        programRunning = false
        toggleButton.text = "再生する"
        statusText.text = "停止しました"
        llm?.cancelGeneration()
        programJob?.cancel()
        programJob = null
        engine?.stop()
    }

    private fun appendLog(line: String) {
        logText.append(line + "\n")
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    override fun onDestroy() {
        // 生成中でもメインスレッドで待たない（close/shutdown は内部で別スレッド処理）
        programSession++
        programRunning = false
        llm?.cancelGeneration()
        programJob?.cancel()
        programJob = null
        llm?.close()
        llm = null
        engine?.shutdown()
        engine = null
        super.onDestroy()
    }
}
