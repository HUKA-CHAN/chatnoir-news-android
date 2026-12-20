package to.chatnoir.news

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.io.ByteArrayOutputStream

/**
 * CureSynth .mid再生（試作）。
 * 単体シンセアプリが高度な保護で新規インストールできないため、
 * 既存アプリの更新として入れて .mid 再生を試すための画面。
 * CureSynth コアは単一スレッド前提なので、再生は専用スレッド1本で行い、
 * 停止・再再生では前のスレッドの終了を待ってから次を始める。
 */
class MidiPlayerActivity : AppCompatActivity() {

    private lateinit var fileNameView: TextView
    private lateinit var timeView: TextView
    private lateinit var statusView: TextView
    private lateinit var playButton: Button
    private lateinit var stopButton: Button

    private var loaded: MidiFile.ParseResult? = null
    private var loadedName: String = ""

    @Volatile
    private var playing = false
    @Volatile
    private var stopRequested = false
    @Volatile
    private var audioTrack: AudioTrack? = null
    private var playThread: Thread? = null

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadFromUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildLayout())
    }

    override fun onDestroy() {
        stopPlayback()
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun buildLayout(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.roundedRect(this@MidiPlayerActivity, Ui.CARD, 12, Ui.DIVIDER)
            setPadding(dp(20), dp(20), dp(20), dp(20))
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(12), dp(12), dp(12), dp(12)) }
        }
        column.addView(TextView(this).apply {
            text = "CureSynth .mid再生（試作）"
            Ui.setTextSize(this, 20f)
            setTextColor(Ui.NAVY)
            typeface = AppFont.bold(this@MidiPlayerActivity)
        })
        column.addView(TextView(this).apply {
            text = "標準MIDIファイル（.mid、Format 0/1）をCureSynth mini移植コアで演奏します。" +
                "ラジオのBGM再生中は、止めてから使ってください。"
            Ui.setTextSize(this, 13f)
            setTextColor(Ui.TEXT_SUB)
            typeface = AppFont.regular(this@MidiPlayerActivity)
            setPadding(0, dp(8), 0, dp(4))
        })
        fileNameView = TextView(this).apply {
            text = "ファイル未選択"
            Ui.setTextSize(this, 15f)
            setTextColor(Ui.TEXT_MAIN)
            typeface = AppFont.bold(this@MidiPlayerActivity)
            setPadding(0, dp(16), 0, dp(2))
        }
        column.addView(fileNameView)
        timeView = TextView(this).apply {
            text = "0:00 / 0:00"
            Ui.setTextSize(this, 15f)
            setTextColor(Ui.TEXT_SUB)
            typeface = AppFont.regular(this@MidiPlayerActivity)
        }
        column.addView(timeView)
        statusView = TextView(this).apply {
            text = ""
            Ui.setTextSize(this, 13f)
            setTextColor(Ui.TEXT_SUB)
            typeface = AppFont.regular(this@MidiPlayerActivity)
            setPadding(0, dp(4), 0, dp(8))
        }
        column.addView(statusView)

        column.addView(Button(this).apply {
            text = ".midファイルを選ぶ"
            Ui.setTextSize(this, 14f)
            typeface = AppFont.regular(this@MidiPlayerActivity)
            setOnClickListener {
                pickFile.launch(arrayOf("audio/midi", "audio/x-midi", "application/octet-stream", "*/*"))
            }
        })
        playButton = Button(this).apply {
            text = "再生"
            Ui.setTextSize(this, 14f)
            typeface = AppFont.regular(this@MidiPlayerActivity)
            isEnabled = false
            setOnClickListener {
                val data = loaded ?: return@setOnClickListener
                startPlayback(data, loadedName)
            }
        }
        column.addView(playButton)
        stopButton = Button(this).apply {
            text = "停止"
            Ui.setTextSize(this, 14f)
            typeface = AppFont.regular(this@MidiPlayerActivity)
            isEnabled = false
            setOnClickListener { stopPlayback() }
        }
        column.addView(stopButton)
        column.addView(Button(this).apply {
            text = "サンプル再生（内蔵の8小節）"
            Ui.setTextSize(this, 14f)
            typeface = AppFont.regular(this@MidiPlayerActivity)
            setOnClickListener {
                try {
                    val parsed = MidiFile.parse(SampleMidi.build())
                    loaded = parsed
                    loadedName = "サンプル（内蔵）"
                    fileNameView.text = loadedName
                    playButton.isEnabled = true
                    startPlayback(parsed, loadedName)
                } catch (e: Exception) {
                    showError("サンプルの生成に失敗しました: ${e.message}")
                }
            }
        })

        return ScrollView(this).apply {
            setBackgroundColor(Ui.BACKGROUND)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            addView(column)
        }
    }

    private fun loadFromUri(uri: Uri) {
        val name = displayName(uri)
        statusView.text = "読み込み中…"
        Thread({
            try {
                val bytes = contentResolver.openInputStream(uri)?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(64 * 1024)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        require(total <= MAX_FILE_BYTES) { "ファイルが大きすぎます（上限20MB）" }
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                } ?: throw IllegalStateException("ファイルを開けませんでした")
                val parsed = MidiFile.parse(bytes)
                require(parsed.events.isNotEmpty()) { "演奏イベントがありません" }
                runOnUiThread {
                    loaded = parsed
                    loadedName = name
                    fileNameView.text = name
                    timeView.text = "0:00 / ${formatTime(parsed.durationMs)}"
                    statusView.text = "読み込み完了（${parsed.events.size}イベント）"
                    playButton.isEnabled = true
                }
            } catch (e: Exception) {
                runOnUiThread { showError("読み込めませんでした: ${e.message ?: e.javaClass.simpleName}") }
            }
        }, "midi-load").apply { isDaemon = true; start() }
    }

    private fun displayName(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) c.getString(idx)?.let { return it }
                }
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment ?: "不明なファイル"
    }

    private fun showError(message: String) {
        statusView.text = message
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(totalSec / 60, totalSec % 60)
    }

    @Synchronized
    private fun startPlayback(data: MidiFile.ParseResult, name: String) {
        stopPlaybackLocked()
        stopRequested = false
        playing = true
        fileNameView.text = name
        statusView.text = "再生中"
        stopButton.isEnabled = true
        playThread = Thread({ runPlayback(data) }, "midi-play").apply { isDaemon = true; start() }
    }

    @Synchronized
    private fun stopPlayback() {
        stopPlaybackLocked()
        if (!isDestroyed) {
            statusView.text = if (loaded != null) "停止しました" else ""
            stopButton.isEnabled = false
        }
    }

    /** 再生スレッドを止め、終了まで待つ。CureSynthへの同時アクセスを防ぐため必ず待つ。 */
    private fun stopPlaybackLocked() {
        val thread = playThread ?: return
        stopRequested = true
        // write() でブロックしていても抜けられるよう、先に止めて流す
        try { audioTrack?.pause(); audioTrack?.flush() } catch (_: Exception) {}
        thread.join(3000)
        playThread = null
        playing = false
    }

    private fun runPlayback(data: MidiFile.ParseResult) {
        var track: AudioTrack? = null
        try {
            CureSynth.nativeInit()
            val minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
            )
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, CHUNK_FRAMES * 4 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            audioTrack = track
            track.play()

            val events = data.events
            val buffer = ShortArray(CHUNK_FRAMES * 2)
            var eventIdx = 0
            var framesRendered = 0L
            val totalMs = data.durationMs + TAIL_MS
            var chunkCount = 0
            while (!stopRequested) {
                val elapsedMs = framesRendered * 1000 / SAMPLE_RATE
                if (elapsedMs > totalMs) break
                while (eventIdx < events.size && events[eventIdx].atMs <= elapsedMs) {
                    CureSynth.nativeSendMidi(events[eventIdx].bytes)
                    eventIdx++
                }
                CureSynth.nativeRender(buffer, CHUNK_FRAMES)
                track.write(buffer, 0, buffer.size)
                framesRendered += CHUNK_FRAMES
                if (++chunkCount % 5 == 0) {
                    val posMs = minOf(elapsedMs, data.durationMs)
                    runOnUiThread {
                        if (playing && !isDestroyed) {
                            timeView.text = "${formatTime(posMs)} / ${formatTime(data.durationMs)}"
                        }
                    }
                }
            }
            // 全チャンネル全ノートオフ（CC123）
            for (ch in 0..15) CureSynth.controlChange(ch, 123, 0)
            if (!stopRequested) {
                // 自然終了: 余韻を少し流してから止める
                CureSynth.nativeRender(buffer, CHUNK_FRAMES)
                track.write(buffer, 0, buffer.size)
            }
        } catch (e: Exception) {
            runOnUiThread {
                if (!isDestroyed) showError("再生に失敗しました: ${e.message ?: e.javaClass.simpleName}")
            }
        } finally {
            try { track?.stop() } catch (_: Exception) {}
            try { track?.release() } catch (_: Exception) {}
            if (audioTrack === track) audioTrack = null
            val wasStopped = stopRequested
            playing = false
            runOnUiThread {
                if (!isDestroyed) {
                    stopButton.isEnabled = false
                    if (!wasStopped) {
                        timeView.text = "${formatTime(data.durationMs)} / ${formatTime(data.durationMs)}"
                        statusView.text = "再生終了"
                    }
                }
            }
        }
    }

    companion object {
        private const val SAMPLE_RATE = 48000
        private const val CHUNK_FRAMES = 1024
        private const val TAIL_MS = 1500L
        private const val MAX_FILE_BYTES = 20 * 1024 * 1024
    }
}

/**
 * 内蔵サンプル曲（オリジナル、8小節、C-Am-F-G×2、112BPM）を
 * Standard MIDI File バイト列として生成する。
 * メロディ=ピアノ(ch0)、ストリングス(ch1)、ベース(ch2)、ドラム(ch9)。
 */
private object SampleMidi {
    private const val DIVISION = 480 // ticks per quarter
    private const val BAR = DIVISION * 4

    private data class Note(val tick: Int, val channel: Int, val note: Int, val velocity: Int, val length: Int)

    fun build(): ByteArray {
        val notes = mutableListOf<Note>()
        // コード進行: ベース音 to トライアド
        val chords = listOf(
            36 to intArrayOf(60, 64, 67), // C
            33 to intArrayOf(57, 60, 64), // Am
            29 to intArrayOf(53, 57, 60), // F
            31 to intArrayOf(55, 59, 62), // G
            36 to intArrayOf(60, 64, 67),
            33 to intArrayOf(57, 60, 64),
            29 to intArrayOf(53, 57, 60),
            31 to intArrayOf(55, 59, 62)
        )
        // メロディ: 小節ごとに (開始拍*2=8分単位, 長さ8分単位, ノート)
        val melody = listOf(
            listOf(Triple(0, 1, 76), Triple(1, 1, 79), Triple(2, 2, 84), Triple(4, 1, 81), Triple(5, 1, 79), Triple(6, 1, 76), Triple(7, 1, 74)),
            listOf(Triple(0, 1, 76), Triple(1, 1, 81), Triple(2, 2, 84), Triple(4, 1, 81), Triple(5, 1, 79), Triple(6, 1, 76), Triple(7, 1, 74)),
            listOf(Triple(0, 1, 77), Triple(1, 1, 81), Triple(2, 2, 84), Triple(4, 1, 81), Triple(5, 1, 79), Triple(6, 1, 77), Triple(7, 1, 76)),
            listOf(Triple(0, 1, 74), Triple(1, 1, 79), Triple(2, 2, 83), Triple(4, 2, 81), Triple(6, 2, 79)),
            listOf(Triple(0, 1, 76), Triple(1, 1, 79), Triple(2, 4, 84), Triple(6, 1, 83), Triple(7, 1, 81)),
            listOf(Triple(0, 4, 81), Triple(4, 2, 79), Triple(6, 2, 76)),
            listOf(Triple(0, 1, 77), Triple(1, 1, 81), Triple(2, 1, 79), Triple(3, 1, 77), Triple(4, 1, 76), Triple(5, 1, 74), Triple(6, 2, 72)),
            listOf(Triple(0, 1, 71), Triple(1, 1, 74), Triple(2, 6, 72))
        )
        for (bar in 0 until 8) {
            val barStart = bar * BAR
            val (bass, triad) = chords[bar]
            // ストリングス: 全音符トライアド
            for (n in triad) notes += Note(barStart, 1, n, 52, BAR - 20)
            // ベース: 4分音符でルート/5度
            for (beat in 0 until 4) {
                val n = if (beat % 2 == 0) bass + 12 else bass + 19
                notes += Note(barStart + beat * DIVISION, 2, n, 96, DIVISION - 30)
            }
            // ドラム: キック1・3拍、スネア2・4拍、ハット8分
            for (beat in 0 until 4) {
                if (beat % 2 == 0) notes += Note(barStart + beat * DIVISION, 9, 36, 104, DIVISION / 2)
                else notes += Note(barStart + beat * DIVISION, 9, 38, 88, DIVISION / 2)
            }
            for (eighth in 0 until 8) {
                notes += Note(barStart + eighth * DIVISION / 2, 9, 42, 52, DIVISION / 4)
            }
            // メロディ
            for ((start8, len8, note) in melody[bar]) {
                notes += Note(
                    barStart + start8 * DIVISION / 2, 0, note, 104,
                    len8 * DIVISION / 2 - 24
                )
            }
        }
        return writeSmf(notes)
    }

    private fun writeSmf(notes: List<Note>): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeInt32(v: Int) { for (s in 24 downTo 0 step 8) out.write((v shr s) and 0xFF) }
        fun writeInt16(v: Int) { out.write((v shr 8) and 0xFF); out.write(v and 0xFF) }

        // チャンネルごとにトラックを分ける
        val channels = notes.map { it.channel }.distinct().sorted()
        out.write("MThd".toByteArray(Charsets.US_ASCII))
        writeInt32(6)
        writeInt16(1) // Format 1
        writeInt16(channels.size + 1) // + テンポトラック
        writeInt16(DIVISION)

        // テンポトラック: 112BPM = 535714us/quarter、4/4
        val tempoTrack = ByteArrayOutputStream()
        tempoTrack.write(0) // delta
        tempoTrack.write(0xFF); tempoTrack.write(0x51); tempoTrack.write(3)
        val mpq = 60_000_000 / 112
        tempoTrack.write((mpq shr 16) and 0xFF); tempoTrack.write((mpq shr 8) and 0xFF); tempoTrack.write(mpq and 0xFF)
        tempoTrack.write(0)
        tempoTrack.write(0xFF); tempoTrack.write(0x58); tempoTrack.write(4)
        tempoTrack.write(4); tempoTrack.write(2); tempoTrack.write(24); tempoTrack.write(8)
        tempoTrack.write(0)
        tempoTrack.write(0xFF); tempoTrack.write(0x2F); tempoTrack.write(0)
        out.write("MTrk".toByteArray(Charsets.US_ASCII))
        writeInt32(tempoTrack.size())
        out.write(tempoTrack.toByteArray())

        val programs = mapOf(0 to 0, 1 to 48, 2 to 33) // ピアノ / ストリングス / フィンガーベース
        for (ch in channels) {
            // (tick, bytes) イベント列。ノートオフを同tickのノートオンより先に
            data class Ev(val tick: Int, val order: Int, val bytes: ByteArray)
            val events = mutableListOf<Ev>()
            programs[ch]?.let { events += Ev(0, 0, byteArrayOf((0xC0 or ch).toByte(), it.toByte())) }
            for (n in notes.filter { it.channel == ch }) {
                events += Ev(n.tick, 1, byteArrayOf((0x90 or ch).toByte(), n.note.toByte(), n.velocity.toByte()))
                events += Ev(n.tick + n.length, 0, byteArrayOf((0x80 or ch).toByte(), n.note.toByte(), 0))
            }
            events.sortWith(compareBy({ it.tick }, { it.order }))
            val track = ByteArrayOutputStream()
            var lastTick = 0
            for (ev in events) {
                writeVarLen(track, ev.tick - lastTick)
                lastTick = ev.tick
                track.write(ev.bytes)
            }
            writeVarLen(track, 0)
            track.write(0xFF); track.write(0x2F); track.write(0)
            out.write("MTrk".toByteArray(Charsets.US_ASCII))
            writeInt32(track.size())
            out.write(track.toByteArray())
        }
        return out.toByteArray()
    }

    private fun writeVarLen(out: ByteArrayOutputStream, value: Int) {
        if (value == 0) { out.write(0); return }
        val stack = mutableListOf<Int>()
        var v = value
        while (v > 0) { stack += v and 0x7F; v = v shr 7 }
        for (i in stack.size - 1 downTo 0) {
            out.write(stack[i] or if (i > 0) 0x80 else 0)
        }
    }
}
