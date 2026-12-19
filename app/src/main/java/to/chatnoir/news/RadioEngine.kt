package to.chatnoir.news

import android.content.Context
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * TTSでセグメントを音声ファイルに合成しながら、できた先頭から順に再生する。
 * セグメントは begin() のあと enqueue() で随時追加でき、台本生成と再生を並行させる。
 * 合成済みファイルはキャッシュに残し、同じ文は次回も再利用する。
 */
class RadioEngine(
    context: Context,
    private val onStatus: (String) -> Unit,
    private val onPlaySegment: (index: Int, segment: Segment, total: Int) -> Unit,
    private val onLog: (String) -> Unit = {}
) {
    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var edgeTts: EdgeTts? = null
    private var voiceMale: Voice? = null
    private var voiceFemale: Voice? = null

    private var scope: CoroutineScope? = null
    @Volatile
    private var mediaPlayer: MediaPlayer? = null

    /** トーク中のBGM（交通情報コーナー風ループ）。発話中は音量を下げる。 */
    @Volatile
    private var bgmPlayer: MediaPlayer? = null
    @Volatile
    var bgmEnabled: Boolean = true

    fun applyBgmEnabled(enabled: Boolean) {
        bgmEnabled = enabled
        if (!enabled) stopBgm() else if (isPlaying) startBgm()
    }

    private fun startBgm() {
        if (!bgmEnabled || bgmPlayer != null) return
        // 初回はBGM合成が入るため専用スレッドで用意する
        controlExecutor.execute {
            val file = RadioBgm.loopFile(appContext) ?: return@execute
            if (!bgmEnabled || !isPlaying || bgmPlayer != null) return@execute
            try {
                bgmPlayer = MediaPlayer().apply {
                    setDataSource(file.absolutePath)
                    isLooping = true
                    setVolume(BGM_VOLUME_BETWEEN, BGM_VOLUME_BETWEEN)
                    prepare()
                    start()
                }
            } catch (_: Exception) {
                bgmPlayer = null
            }
        }
    }

    private fun stopBgm() {
        val player = bgmPlayer
        bgmPlayer = null
        if (player != null) {
            controlExecutor.execute {
                try { player.stop() } catch (_: Exception) {}
                try { player.release() } catch (_: Exception) {}
            }
        }
    }

    private fun setBgmVolume(volume: Float) {
        try { bgmPlayer?.setVolume(volume, volume) } catch (_: Exception) {}
    }

    /**
     * 番組セッション番号。begin()/stop() のたびに進める。
     * ブロッキングな音声合成（edge-tts等）はキャンセルで即座には止まらないため、
     * 合成・再生ループはセッションが変わっていたら次のセグメントへ進まず終了する。
     * 停止後も合成が続いて端末を圧迫したり、再開した番組の状態を
     * 古いループが上書きしたりするのを防ぐ。
     */
    private val sessionId = AtomicInteger(0)

    /**
     * MediaPlayer/TTS の停止・解放専用スレッド。
     * stop()/release() はネイティブ側で待つことがあるため、
     * メインスレッド（停止ボタンの処理）では実行しない。
     */
    private val controlExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "radio-engine-control").apply { isDaemon = true }
    }

    // 逐次追加される台本キュー
    private val queueLock = Any()
    private val queue = mutableListOf<Segment>()
    private val queueFiles = mutableListOf<File>()
    private val available = MutableStateFlow(0)
    private val productionFinished = MutableStateFlow(false)
    private val readyCount = MutableStateFlow(0)

    @Volatile
    var isPlaying: Boolean = false
        private set

    private val pendingUtterances = mutableMapOf<String, (Boolean) -> Unit>()

    companion object {
        /** 発話中のBGM音量（ダッキング）と、セグメント間の音量。 */
        private const val BGM_VOLUME_TALK = 0.06f
        private const val BGM_VOLUME_BETWEEN = 0.16f
    }

    /** 読み上げ用テキスト。画面表示はそのまま、TTSに渡す文字列だけ置換する。
     *  ト書き（（笑顔で）等）だけ読み上げず、台詞の続きや補足など内容を含む
     *  括弧書きは括弧だけ外して読み上げる（一律除去すると歯抜けになるため）。 */
    private fun speechText(text: String): String {
        val s = text.replace("CHATNOIRニュース", "ニュース")
        // 裏台本（文字数表記や演出・指示文）が残っていたら読み上げでも落とす
        return RadioMetaText.clean(RadioParentheses.clean(s))
            .replace(Regex("\\s+"), " ").trim()
    }

    fun initTts(onReady: (Boolean) -> Unit) {
        tts = TextToSpeech(appContext) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                tts?.language = Locale.JAPAN
                pickVoices()
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        utteranceId?.let { id ->
                            synchronized(pendingUtterances) { pendingUtterances.remove(id) }?.invoke(true)
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        utteranceId?.let { id ->
                            synchronized(pendingUtterances) { pendingUtterances.remove(id) }?.invoke(false)
                        }
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        utteranceId?.let { id ->
                            synchronized(pendingUtterances) { pendingUtterances.remove(id) }?.invoke(false)
                        }
                    }
                })
            }
            onReady(ttsReady)
        }
    }

    private fun pickVoices() {
        try {
            val jaVoices = tts?.voices?.filter { it.locale.language == "ja" }?.sortedBy { it.name } ?: emptyList()
            if (jaVoices.size >= 2) {
                voiceFemale = jaVoices[0]
                voiceMale = jaVoices[1]
            } else if (jaVoices.size == 1) {
                voiceFemale = jaVoices[0]
                voiceMale = jaVoices[0]
            }
        } catch (e: Exception) {
            // 音声リストが取れないエンジンではピッチ差で2役を演じ分ける
        }
    }

    /** AI音声合成（edge-tts）を設定する。準備できていれば端末TTSより優先する。 */
    fun setEdgeTts(edge: EdgeTts) {
        edgeTts = edge
    }

    /** 番組を開始する。セグメントは enqueue() で順次追加する。 */
    fun begin() {
        val engine = tts
        val edge = edgeTts?.takeIf { it.isReady }
        if ((engine == null || !ttsReady) && edge == null) {
            onStatus("音声合成の準備ができていません")
            return
        }
        stopInternal()
        synchronized(queueLock) {
            queue.clear()
            queueFiles.clear()
        }
        available.value = 0
        readyCount.value = 0
        productionFinished.value = false

        val session = sessionId.incrementAndGet()
        val job = SupervisorJob()
        val newScope = CoroutineScope(job + Dispatchers.Default)
        scope = newScope
        isPlaying = true
        startBgm()

        // 合成ループ: キューに届いたセグメントから順に音声ファイルを作る
        newScope.launch {
            var index = 0
            var edgeOkReported = false
            while (isActive && sessionId.get() == session) {
                while (available.value <= index && !productionFinished.value) {
                    delay(100)
                    if (sessionId.get() != session) return@launch
                }
                if (index >= available.value) break
                val seg = segmentAt(index) ?: break
                val file = fileAt(index) ?: break
                if (!(file.exists() && file.length() > 1024)) {
                    val who = if (seg.speaker == ScriptBuilder.HOST_F) "アカリ" else "ダイチ"
                    val edgeOk = edge != null &&
                        edge.synthesize(speechText(seg.text), seg.speaker, file) {
                            sessionId.get() != session
                        } &&
                        file.exists() && file.length() > 1024
                    // 合成（ブロッキング）の間に停止されていたら、ここで終わる。
                    // 次のセグメントの合成を続けたり、再開した番組の
                    // readyCount を上書きしたりしない。
                    if (!isActive || sessionId.get() != session) return@launch
                    if (edge != null) {
                        if (edgeOk) {
                            if (!edgeOkReported) {
                                edgeOkReported = true
                                onLog("合成OK: AI音声（edge-tts）で合成しています")
                            }
                        } else {
                            onLog("合成失敗[$who]: ${edge.lastError ?: "原因不明"} → 端末TTSで代替")
                        }
                    }
                    if (!edgeOk && engine != null && ttsReady) {
                        synthesize(engine, seg, file, "seg$index")
                    }
                }
                if (!isActive || sessionId.get() != session) return@launch
                readyCount.value = index + 1
                index++
            }
        }

        // 再生ループ: 合成できたセグメントから順に再生する
        newScope.launch {
            var index = 0
            while (isActive && sessionId.get() == session) {
                while (readyCount.value <= index && !(productionFinished.value && index >= available.value)) {
                    delay(100)
                    if (sessionId.get() != session) return@launch
                }
                if (index >= available.value) break
                val seg = segmentAt(index) ?: break
                val file = fileAt(index) ?: break
                if (!file.exists()) {
                    index++
                    continue
                }
                onPlaySegment(index, seg, available.value)
                playFile(file, session)
                index++
            }
            // 停止・再開済みの古いループは、新しい番組の状態を上書きしない
            if (sessionId.get() == session) {
                isPlaying = false
                stopBgm()
                onStatus("再生が終わりました")
            }
        }
    }

    /** 台本セグメントを追加する。begin() のあと、生成できた順に呼ぶ。 */
    fun enqueue(newSegments: List<Segment>) {
        if (newSegments.isEmpty()) return
        val segDir = File(appContext.cacheDir, "segments").apply { mkdirs() }
        synchronized(queueLock) {
            for (seg in newSegments) {
                val index = queue.size
                // 音声エンジンごとにキャッシュを分ける（AI音声と端末TTSで声が混ざらないように）
                // edge-tts は MP3、端末TTS は WAV を書くので拡張子もエンジンに合わせる
                val useEdge = edgeTts?.isReady == true
                val engineTag = if (useEdge) "v3f:" else "v2t:"
                val ext = if (useEdge) "mp3" else "wav"
                val hash = (engineTag + seg.speaker.toString() + ":" + speechText(seg.text)).hashCode().toUInt().toString(16)
                queue += seg
                queueFiles += File(segDir, "seg_${index}_$hash.$ext")
            }
            available.value = queue.size
        }
    }

    /** これ以上セグメントが来ないことを知らせる。 */
    fun finish() {
        productionFinished.value = true
    }

    /** 一括で台本を渡して再生する（従来方式の互換用）。 */
    fun start(segments: List<Segment>) {
        begin()
        enqueue(segments)
        finish()
    }

    private fun segmentAt(index: Int): Segment? =
        synchronized(queueLock) { queue.getOrNull(index) }

    private fun fileAt(index: Int): File? =
        synchronized(queueLock) { queueFiles.getOrNull(index) }

    private suspend fun synthesize(engine: TextToSpeech, seg: Segment, file: File, utteranceId: String) {
        // 話者ごとに声を切り替える（声が1つしかない場合はピッチで演じ分ける）
        val femaleVoice = voiceFemale
        val maleVoice = voiceMale
        if (femaleVoice != null && maleVoice != null && femaleVoice.name != maleVoice.name) {
            engine.voice = if (seg.speaker == ScriptBuilder.HOST_F) femaleVoice else maleVoice
            engine.setPitch(1.0f)
        } else {
            if (femaleVoice != null) engine.voice = femaleVoice
            engine.setPitch(if (seg.speaker == ScriptBuilder.HOST_F) 1.15f else 0.85f)
        }
        engine.setSpeechRate(1.05f)
        suspendCancellableCoroutine { cont ->
            synchronized(pendingUtterances) {
                pendingUtterances[utteranceId] = { ok -> if (cont.isActive) cont.resume(ok) }
            }
            val result = engine.synthesizeToFile(speechText(seg.text), null, file, utteranceId)
            if (result != TextToSpeech.SUCCESS) {
                synchronized(pendingUtterances) { pendingUtterances.remove(utteranceId) }
                if (cont.isActive) cont.resume(false)
            }
            cont.invokeOnCancellation {
                synchronized(pendingUtterances) { pendingUtterances.remove(utteranceId) }
            }
        }
    }

    /** プレイヤーの停止・解放を専用スレッドで行う（メインスレッドを待たせない）。 */
    private fun releasePlayerAsync(player: MediaPlayer) {
        if (mediaPlayer === player) mediaPlayer = null
        controlExecutor.execute {
            try { player.stop() } catch (_: Exception) {}
            try { player.release() } catch (_: Exception) {}
        }
    }

    private suspend fun playFile(file: File, session: Int) {
        suspendCancellableCoroutine { cont ->
            val player = MediaPlayer()
            if (sessionId.get() == session) mediaPlayer = player
            try {
                player.setDataSource(file.absolutePath)
                player.setOnCompletionListener {
                    setBgmVolume(BGM_VOLUME_BETWEEN)
                    it.release()
                    if (mediaPlayer === it) mediaPlayer = null
                    if (cont.isActive) cont.resume(Unit)
                }
                player.setOnErrorListener { mp, _, _ ->
                    mp.release()
                    if (mediaPlayer === mp) mediaPlayer = null
                    if (cont.isActive) cont.resume(Unit)
                    true
                }
                player.prepare()
                // prepare 中に停止されていたら再生を始めない
                if (!cont.isActive || sessionId.get() != session) {
                    releasePlayerAsync(player)
                } else {
                    setBgmVolume(BGM_VOLUME_TALK)
                    player.start()
                }
            } catch (e: Exception) {
                releasePlayerAsync(player)
                if (cont.isActive) cont.resume(Unit)
            }
            cont.invokeOnCancellation {
                // キャンセル処理は停止ボタンのメインスレッドで走るため、
                // ネイティブ側で待つ可能性のある stop()/release() は別スレッドへ回す
                releasePlayerAsync(player)
            }
        }
    }

    fun stop() {
        stopInternal()
        isPlaying = false
        onStatus("停止しました")
    }

    /**
     * 合成・再生ループを止める。メインスレッドから呼ばれるため、
     * ネイティブ側で待つ可能性のある処理（MediaPlayer/TTS の停止・解放）は
     * 専用スレッドへ回し、ここでは待たない。
     */
    private fun stopInternal() {
        // セッションを進め、ブロッキング処理中の古いループが
        // 次のセグメントへ進まないようにする
        val afterStop = sessionId.incrementAndGet()
        stopBgm()
        scope?.cancel()
        scope = null
        // 進行中の edge-tts 合成接続を切る（最大45秒の待ちを残さない）
        edgeTts?.cancelCurrent()
        val player = mediaPlayer
        mediaPlayer = null
        val ttsToStop = tts
        synchronized(pendingUtterances) { pendingUtterances.clear() }
        controlExecutor.execute {
            if (player != null) {
                try { player.stop() } catch (_: Exception) {}
                try { player.release() } catch (_: Exception) {}
            }
            // 既に次の番組が始まっていたら、その合成を止めてしまわないよう触らない
            if (sessionId.get() == afterStop) {
                try { ttsToStop?.stop() } catch (_: Exception) {}
            }
        }
    }

    fun shutdown() {
        stopInternal()
        isPlaying = false
        val ttsToShutdown = tts
        tts = null
        ttsReady = false
        edgeTts?.release()
        edgeTts = null
        // TTS の shutdown もメインスレッドでは待たない
        controlExecutor.execute {
            try { ttsToShutdown?.shutdown() } catch (_: Exception) {}
        }
    }
}
