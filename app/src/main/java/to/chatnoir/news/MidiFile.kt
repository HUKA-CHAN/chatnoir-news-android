package to.chatnoir.news

/**
 * Standard MIDI File (.mid) の最小パーサ。
 * Format 0/1、テンポ変更、ランニングステータス、SysEx読み飛ばしに対応し、
 * チャンネルメッセージを再生時刻（ミリ秒）付きイベント列へ変換する。
 */
object MidiFile {
    data class Event(val atMs: Long, val bytes: ByteArray)

    class ParseResult(val events: List<Event>, val durationMs: Long)

    fun parse(data: ByteArray): ParseResult {
        val r = Reader(data)
        require(r.readString(4) == "MThd") { "MThdがありません" }
        val headerLen = r.readInt32()
        val format = r.readInt16()
        val trackCount = r.readInt16()
        val division = r.readInt16()
        require(format == 0 || format == 1) { "未対応のフォーマットです: $format" }
        require(division and 0x8000 == 0) { "SMPTE分割には未対応です" }
        r.skip(headerLen - 6)

        // tick -> (時刻ms計算用の生イベント)
        data class Raw(val tick: Long, val order: Int, val bytes: ByteArray?)
        val raw = mutableListOf<Raw>()
        val tempos = mutableListOf<Pair<Long, Int>>() // tick to microseconds per quarter
        var order = 0

        repeat(trackCount) {
            require(r.readString(4) == "MTrk") { "MTrkがありません" }
            val trackLen = r.readInt32()
            val trackEnd = r.pos + trackLen
            var tick = 0L
            var runningStatus = 0
            while (r.pos < trackEnd) {
                tick += r.readVarLen()
                var status = r.readByte()
                if (status and 0x80 == 0) {
                    // ランニングステータス
                    r.pos--
                    status = runningStatus
                }
                when {
                    status == 0xFF -> {
                        val type = r.readByte()
                        val len = r.readVarLen().toInt()
                        if (type == 0x51 && len == 3) {
                            val mpq = (r.readByte() shl 16) or (r.readByte() shl 8) or r.readByte()
                            tempos += tick to mpq
                        } else {
                            r.skip(len)
                        }
                        runningStatus = 0
                    }
                    status == 0xF0 || status == 0xF7 -> {
                        val len = r.readVarLen().toInt()
                        r.skip(len)
                        runningStatus = 0
                    }
                    status in 0x80..0xEF -> {
                        runningStatus = status
                        val dataLen = if (status and 0xF0 == 0xC0 || status and 0xF0 == 0xD0) 1 else 2
                        val bytes = ByteArray(1 + dataLen)
                        bytes[0] = status.toByte()
                        for (i in 0 until dataLen) bytes[1 + i] = r.readByte().toByte()
                        raw += Raw(tick, order++, bytes)
                    }
                    else -> throw IllegalArgumentException("不正なステータス: $status")
                }
            }
            r.pos = trackEnd
        }

        // テンポマップで tick -> ms 変換
        tempos.sortBy { it.first }
        fun tickToMs(tick: Long): Long {
            var ms = 0.0
            var lastTick = 0L
            var mpq = 500_000 // 120BPM
            for ((t, m) in tempos) {
                if (t >= tick) break
                ms += (t - lastTick).toDouble() * mpq / division / 1000.0
                lastTick = t
                mpq = m
            }
            ms += (tick - lastTick).toDouble() * mpq / division / 1000.0
            return ms.toLong()
        }

        val events = raw
            .sortedWith(compareBy({ it.tick }, { it.order }))
            .map { Event(tickToMs(it.tick), it.bytes!!) }
        val duration = events.lastOrNull()?.atMs ?: 0L
        return ParseResult(events, duration)
    }

    private class Reader(private val data: ByteArray) {
        var pos = 0
        fun readByte(): Int {
            require(pos < data.size) { "ファイルが途中で終わっています" }
            return data[pos++].toInt() and 0xFF
        }
        fun readInt16(): Int = (readByte() shl 8) or readByte()
        fun readInt32(): Int = (readByte() shl 24) or (readByte() shl 16) or (readByte() shl 8) or readByte()
        fun readString(n: Int): String {
            val s = String(data, pos, n, Charsets.US_ASCII)
            pos += n
            return s
        }
        fun readVarLen(): Long {
            var value = 0L
            repeat(4) {
                val b = readByte()
                value = (value shl 7) or (b and 0x7F).toLong()
                if (b and 0x80 == 0) return value
            }
            return value
        }
        fun skip(n: Int) { pos += n }
    }
}
