package to.chatnoir.news

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

/**
 * トーク中BGM。交通情報コーナー風のオリジナル曲（132BPM・8小節ループ）を
 * CureSynth mini 移植コアでMIDI演奏する。
 * 演奏・レンダリングは専用スレッドで行い、音量はダッキング用に外から変える。
 */
class RadioBgm {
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

    fun stop() {
        running = false
        val t = track
        track = null
        try { t?.pause(); t?.flush(); t?.release() } catch (_: Exception) {}
        thread = null
    }

    private data class Event(val atFrame: Long, val bytes: ByteArray)

    private fun buildEvents(): Pair<List<Event>, Long> {
        val beat = (60.0 / 132.0 * SAMPLE_RATE).toLong()
        val bar = beat * 4
        val loopFrames = bar * 8
        val events = mutableListOf<Event>()
        fun note(at: Long, ch: Int, n: Int, vel: Int, lenFrames: Long) {
            events += Event(at, byteArrayOf((0x90 or ch).toByte(), n.toByte(), vel.toByte()))
            events += Event(at + lenFrames, byteArrayOf((0x80 or ch).toByte(), n.toByte(), 0))
        }
        // プログラム: メロディ=ピアノ(0)、アルペジオ=エレピ(4)、ベース=エレキベース(33)、パッド=ストリングス(48)
        events += Event(0, byteArrayOf(0xC0.toByte(), 0))
        events += Event(0, byteArrayOf(0xC1.toByte(), 4))
        events += Event(0, byteArrayOf(0xC2.toByte(), 33))
        events += Event(0, byteArrayOf(0xC3.toByte(), 48))

        val chords = listOf(
            36 to intArrayOf(60, 64, 67),
            33 to intArrayOf(57, 60, 64),
            29 to intArrayOf(53, 57, 60),
            31 to intArrayOf(55, 59, 62)
        )
        for (b in 0 until 8) {
            val (bass, triad) = chords[b % 4]
            val bs = b * bar
            for (i in 0 until 4) {
                note(bs + i * beat, 2, bass + 12, 100, beat * 9 / 10)
                note(bs + i * beat, 9, 36, 110, beat / 2) // kick
                note(bs + i * beat + beat / 2, 9, 42, 60, beat / 4) // hat
                if (i == 1 || i == 3) note(bs + i * beat, 9, 38, 90, beat / 2) // snare
            }
            for (s in 0 until 16) {
                note(bs + s * beat / 4, 1, triad[s % 3] + 12, 55, beat / 4)
            }
            for (n in triad) note(bs, 3, n, 45, bar)
        }
        // オリジナルメロディ（音, 小節内の開始拍, 長さ拍）
        val melody = listOf(
            Triple(72, 0, 1), Triple(76, 1, 1), Triple(79, 2, 2),
            Triple(76, 0, 1), Triple(72, 1, 1), Triple(74, 2, 2),
            Triple(72, 0, 1), Triple(69, 1, 1), Triple(72, 2, 2),
            Triple(74, 0, 1), Triple(71, 1, 1), Triple(67, 2, 2),
            Triple(72, 0, 1), Triple(76, 1, 1), Triple(79, 2, 1), Triple(81, 3, 1),
            Triple(79, 0, 2), Triple(76, 2, 2),
            Triple(77, 0, 1), Triple(76, 1, 1), Triple(74, 2, 2),
            Triple(71, 0, 1), Triple(74, 1, 1), Triple(72, 2, 2)
        )
        val counts = intArrayOf(3, 3, 3, 3, 4, 2, 3, 3)
        var idx = 0
        for (b in 0 until 8) {
            repeat(counts[b]) {
                val (n, startBeat, lenBeat) = melody[idx++]
                note(b * bar + startBeat * beat, 0, n, 105, lenBeat * beat * 95 / 100)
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

            val (events, loopFrames) = buildEvents()
            val buffer = ShortArray(CHUNK_FRAMES * 2)
            var pos = 0L
            var eventIdx = 0
            while (running) {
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
    }
}
