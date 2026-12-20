package to.chatnoir.news

import android.content.Context
import android.media.AudioAttributes
import android.net.Uri
import android.media.AudioFormat
import android.media.AudioTrack

/**
 * トーク中BGM。交通情報コーナー風のオリジナル曲（8小節ループ）を
 * CureSynth mini 移植コアでMIDI演奏する。
 * ニュースカテゴリごとにテンポ・音色・コード進行・旋律パターンを変え、
 * カテゴリが変わったら [setStyle] で曲調を切り替える。
 * 演奏・レンダリングは専用スレッドで行い、音量はダッキング用に外から変える。
 */
class RadioBgm(private val context: Context? = null) {
    @Volatile
    private var running = false
    private var thread: Thread? = null
    @Volatile
    private var track: AudioTrack? = null
    @Volatile
    var volume: Float = 0.16f
        set(value) {
            field = value
            try { track?.setVolume(value) } catch (_: Exception) {}
        }

    fun start() {
        if (running) return
        running = true
        thread = Thread({ runLoop() }, "radio-bgm").apply { isDaemon = true; start() }
    }

    /**
     * カテゴリ名に応じたBGMへ切り替える（次のチャンク境界で反映）。
     * そのカテゴリに.midが指定されていればそれをループ再生し、
     * 指定がなければ内蔵の曲調を使う。
     */
    fun setStyle(channelName: String) {
        val uri = context?.let { Prefs.bgmMidiUri(it, channelName) }
        if (uri != null && context != null) {
            Thread {
                val loaded = try {
                    val bytes = context.contentResolver.openInputStream(Uri.parse(uri))?.use { it.readBytes() }
                    if (bytes != null) {
                        val parsed = MidiFile.parse(bytes)
                        val events = parsed.events.map { Event(it.atMs * SAMPLE_RATE / 1000, it.bytes) }
                        val loop = maxOf(parsed.durationMs * SAMPLE_RATE / 1000, SAMPLE_RATE.toLong())
                        events to loop
                    } else null
                } catch (_: Exception) { null }
                pendingSource = loaded ?: buildEvents(styleFor(channelName))
            }.apply { isDaemon = true; start() }
        } else {
            pendingSource = buildEvents(styleFor(channelName))
        }
    }

    @Volatile
    private var pendingSource: Pair<List<Event>, Long>? = null

    fun stop() {
        running = false
        val t = track
        track = null
        try { t?.pause(); t?.flush(); t?.release() } catch (_: Exception) {}
        thread = null
    }

    private data class Event(val atFrame: Long, val bytes: ByteArray)

    /** カテゴリ別の曲調。programs は [メロディ, アルペジオ, ベース, パッド] のGM番号。 */
    private data class Style(
        val bpm: Int,
        val programs: IntArray,
        val chords: List<Pair<Int, IntArray>>,
        /** 小節ごとの旋律: コードトーンのインデックス列（0=ルート,1=3度,2=5度,3=ルート+1oct…） */
        val melodyPattern: List<IntArray>,
        val drums: Boolean = true
    )

    private fun styleFor(channelName: String): Style = when (channelName) {
        "国内" -> Style(112, intArrayOf(12, 4, 33, 48), CHORDS_C, PATTERN_CALM) // マリンバ
        "国際" -> Style(100, intArrayOf(73, 46, 32, 48), CHORDS_AM, PATTERN_CALM) // フルート＋ハープ
        "経済" -> Style(96, intArrayOf(4, 26, 32, 89), CHORDS_F, PATTERN_CALM) // エレピ＋ジャズギター
        "エンタメ" -> Style(140, intArrayOf(80, 4, 38, 48), CHORDS_C, PATTERN_POP) // シンセリード
        "スポーツ" -> Style(152, intArrayOf(62, 30, 38, 48), CHORDS_G, PATTERN_POP) // ブラス
        "テクノロジー" -> Style(124, intArrayOf(81, 98, 39, 90), CHORDS_AM, PATTERN_TECH) // ノコギリ波＋FX
        "科学" -> Style(88, intArrayOf(10, 46, 32, 91), CHORDS_F, PATTERN_CALM, drums = false) // オルゴール
        "千葉" -> Style(116, intArrayOf(24, 4, 33, 48), CHORDS_G, PATTERN_POP) // ナイロンギター
        else -> Style(132, intArrayOf(0, 4, 33, 48), CHORDS_C, PATTERN_POP) // トップ等: ピアノ
    }

    private fun buildEvents(style: Style): Pair<List<Event>, Long> {
        val beat = (60.0 / style.bpm * SAMPLE_RATE).toLong()
        val bar = beat * 4
        val loopFrames = bar * 8
        val events = mutableListOf<Event>()
        fun note(at: Long, ch: Int, n: Int, vel: Int, lenFrames: Long) {
            events += Event(at, byteArrayOf((0x90 or ch).toByte(), n.toByte(), vel.toByte()))
            events += Event(at + lenFrames, byteArrayOf((0x80 or ch).toByte(), n.toByte(), 0))
        }
        for (ch in 0..3) events += Event(0, byteArrayOf((0xC0 or ch).toByte(), style.programs[ch].toByte()))

        for (b in 0 until 8) {
            val (bass, triad) = style.chords[b % 4]
            val bs = b * bar
            for (i in 0 until 4) {
                note(bs + i * beat, 2, bass + 12, 100, beat * 9 / 10)
                if (style.drums) {
                    note(bs + i * beat, 9, 36, 110, beat / 2) // kick
                    note(bs + i * beat + beat / 2, 9, 42, 60, beat / 4) // hat
                    if (i == 1 || i == 3) note(bs + i * beat, 9, 38, 90, beat / 2) // snare
                }
            }
            for (s in 0 until 16) {
                note(bs + s * beat / 4, 1, triad[s % 3] + 12, 55, beat / 4)
            }
            for (n in triad) note(bs, 3, n, 45, bar)
            // 旋律: コードトーンをパターン順に、1拍ずつ
            val pattern = style.melodyPattern[b % style.melodyPattern.size]
            for ((i, idx) in pattern.withIndex()) {
                val tone = triad[idx % 3] + 12 + (idx / 3) * 12
                note(bs + i * beat, 0, tone, 105, beat * 95 / 100)
            }
        }
        return events.sortedBy { it.atFrame } to loopFrames
    }

    private fun runLoop() {
        try {
            CureSynth.nativeInit()
            val minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
            )
            val audioTrack = AudioTrack.Builder()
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
            track = audioTrack
            audioTrack.setVolume(volume)
            audioTrack.play()

            var (events, loopFrames) = pendingSource ?: buildEvents(styleFor("トップ"))
            pendingSource = null
            val buffer = ShortArray(CHUNK_FRAMES * 2)
            var pos = 0L
            var eventIdx = 0
            while (running) {
                val next = pendingSource
                if (next != null) {
                    pendingSource = null
                    for (ch in 0..15) CureSynth.controlChange(ch, 123, 0)
                    events = next.first
                    loopFrames = next.second
                    pos = 0
                    eventIdx = 0
                }
                val chunkEnd = pos + CHUNK_FRAMES
                while (eventIdx < events.size && events[eventIdx].atFrame < chunkEnd) {
                    CureSynth.nativeSendMidi(events[eventIdx].bytes)
                    eventIdx++
                }
                CureSynth.nativeRender(buffer, CHUNK_FRAMES)
                audioTrack.write(buffer, 0, buffer.size)
                pos += CHUNK_FRAMES
                if (pos >= loopFrames) {
                    pos -= loopFrames
                    eventIdx = 0
                }
            }
            // 全ノートオフ
            for (ch in 0..15) CureSynth.controlChange(ch, 123, 0)
            try { audioTrack.stop(); audioTrack.release() } catch (_: Exception) {}
            if (track === audioTrack) track = null
        } catch (_: Exception) {
            // BGMが鳴らなくても番組自体は続ける
        }
    }

    companion object {
        private const val SAMPLE_RATE = 48000
        private const val CHUNK_FRAMES = 1024

        // コード進行（ベース音 to トライアド）
        private val CHORDS_C = listOf(
            36 to intArrayOf(60, 64, 67), 33 to intArrayOf(57, 60, 64),
            29 to intArrayOf(53, 57, 60), 31 to intArrayOf(55, 59, 62)
        )
        private val CHORDS_AM = listOf(
            33 to intArrayOf(57, 60, 64), 29 to intArrayOf(53, 57, 60),
            36 to intArrayOf(60, 64, 67), 31 to intArrayOf(55, 59, 62)
        )
        private val CHORDS_F = listOf(
            29 to intArrayOf(53, 57, 60), 36 to intArrayOf(60, 64, 67),
            33 to intArrayOf(57, 60, 64), 34 to intArrayOf(58, 62, 65)
        )
        private val CHORDS_G = listOf(
            31 to intArrayOf(55, 59, 62), 36 to intArrayOf(60, 64, 67),
            33 to intArrayOf(57, 60, 64), 38 to intArrayOf(62, 66, 69)
        )

        // 旋律パターン（小節ごとに4音、コードトーンのインデックス）
        private val PATTERN_POP = listOf(
            intArrayOf(3, 4, 5, 4), intArrayOf(4, 3, 4, 5),
            intArrayOf(3, 2, 3, 4), intArrayOf(4, 2, 1, 3)
        )
        private val PATTERN_CALM = listOf(
            intArrayOf(3, 2, 1, 2), intArrayOf(2, 3, 2, 1),
            intArrayOf(1, 2, 3, 2), intArrayOf(2, 1, 2, 3)
        )
        private val PATTERN_TECH = listOf(
            intArrayOf(3, 5, 4, 5), intArrayOf(5, 4, 3, 4),
            intArrayOf(4, 5, 3, 5), intArrayOf(5, 3, 4, 3)
        )
    }
}
