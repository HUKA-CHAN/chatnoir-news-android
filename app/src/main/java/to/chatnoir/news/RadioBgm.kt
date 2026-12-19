package to.chatnoir.news

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.random.Random

/**
 * トーク中BGM（交通情報コーナー風のオリジナル・シンセループ）を
 * アプリ側で合成してWAVキャッシュに書き出す。音声ファイルを同梱しないため。
 * 132BPM・8小節、C-Am-F-G のコード進行にアルペジオとメロディを重ねる。
 */
object RadioBgm {
    private const val SAMPLE_RATE = 44100
    private const val BPM = 132.0
    private const val BARS = 8
    private const val FILE_NAME = "bgm_loop_v1.wav"

    /** BGMのWAVファイルを用意して返す（あれば再利用）。失敗時は null。 */
    fun loopFile(context: Context): File? {
        val file = File(context.cacheDir, FILE_NAME)
        if (file.exists() && file.length() > 100_000) return file
        return try {
            writeWav(file, synthesize())
            file
        } catch (_: Exception) {
            null
        }
    }

    private fun freq(midi: Int): Double = 440.0 * 2.0.pow((midi - 69) / 12.0)

    private fun synthesize(): DoubleArray {
        val beat = 60.0 / BPM
        val total = (BARS * 4 * beat * SAMPLE_RATE).toInt()
        val out = DoubleArray(total)
        val chords = listOf(
            48 to intArrayOf(60, 64, 67),
            45 to intArrayOf(57, 60, 64),
            41 to intArrayOf(53, 57, 60),
            43 to intArrayOf(55, 59, 62)
        )
        val rng = Random(7)

        fun add(startSec: Double, lengthSec: Double, midi: Int, amp: Double, kind: Int) {
            val i0 = (startSec * SAMPLE_RATE).toInt()
            val i1 = min(total, ((startSec + lengthSec) * SAMPLE_RATE).toInt())
            val f = freq(midi)
            for (i in i0 until i1) {
                val t = (i - i0).toDouble() / SAMPLE_RATE
                val w = when (kind) {
                    1 -> 2.0 * abs(2.0 * ((f * t) % 1.0) - 1.0) - 1.0 // triangle
                    2 -> sign(sin(2.0 * PI * f * t)) * 0.6 // square
                    else -> sin(2.0 * PI * f * t)
                }
                val env = min(1.0, t / 0.01) * exp(-t * 2.2)
                out[i] += amp * w * env
            }
        }

        for (bar in 0 until BARS) {
            val (bass, triad) = chords[bar % 4]
            val bs = bar * 4 * beat
            for (b in 0 until 4) {
                add(bs + b * beat, beat * 0.9, bass + 12, 0.20, 1)
                // kick
                val k0 = ((bs + b * beat) * SAMPLE_RATE).toInt()
                val kLen = (0.12 * SAMPLE_RATE).toInt()
                for (i in 0 until kLen) {
                    if (k0 + i >= total) break
                    val t = i.toDouble() / SAMPLE_RATE
                    out[k0 + i] += 0.35 * sin(2.0 * PI * (120.0 - 60.0 * t / 0.12) * t) * exp(-t * 25.0)
                }
                // hat (offbeat)
                val h0 = ((bs + b * beat + beat / 2) * SAMPLE_RATE).toInt()
                val hLen = (0.04 * SAMPLE_RATE).toInt()
                for (i in 0 until hLen) {
                    if (h0 + i >= total) break
                    val t = i.toDouble() / SAMPLE_RATE
                    out[h0 + i] += 0.05 * (rng.nextDouble() * 2.0 - 1.0) * exp(-t * 120.0)
                }
            }
            for (s in 0 until 16) {
                add(bs + s * beat / 4, beat / 4 * 1.4, triad[s % 3] + 12, 0.07, 2)
            }
            for (note in triad) add(bs, 4 * beat, note, 0.035, 0)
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
        for (bar in 0 until BARS) {
            repeat(counts[bar]) {
                val (note, startBeat, lenBeat) = melody[idx++]
                add(bar * 4 * beat + startBeat * beat, lenBeat * beat * 0.95, note, 0.14, 1)
            }
        }

        for (i in out.indices) out[i] = tanh(out[i] * 1.2) * 0.85
        return out
    }

    private fun writeWav(file: File, samples: DoubleArray) {
        val dataSize = samples.size * 2
        FileOutputStream(file).use { fos ->
            fun writeIntLE(v: Int) {
                fos.write(v and 0xff); fos.write((v shr 8) and 0xff)
                fos.write((v shr 16) and 0xff); fos.write((v shr 24) and 0xff)
            }
            fun writeShortLE(v: Int) {
                fos.write(v and 0xff); fos.write((v shr 8) and 0xff)
            }
            fos.write("RIFF".toByteArray(Charsets.US_ASCII))
            writeIntLE(36 + dataSize)
            fos.write("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            writeIntLE(16)
            writeShortLE(1) // PCM
            writeShortLE(1) // mono
            writeIntLE(SAMPLE_RATE)
            writeIntLE(SAMPLE_RATE * 2)
            writeShortLE(2)
            writeShortLE(16)
            fos.write("data".toByteArray(Charsets.US_ASCII))
            writeIntLE(dataSize)
            val buf = ByteArray(8192)
            var pos = 0
            for (s in samples) {
                val v = (s.coerceIn(-1.0, 1.0) * 32767).toInt()
                buf[pos++] = (v and 0xff).toByte()
                buf[pos++] = ((v shr 8) and 0xff).toByte()
                if (pos == buf.size) {
                    fos.write(buf)
                    pos = 0
                }
            }
            if (pos > 0) fos.write(buf, 0, pos)
        }
    }
}
