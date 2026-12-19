package to.chatnoir.news

/**
 * CureSynth mini（keshikan氏作、STM32H7用MIDI音源、GPLv3）のAndroid移植コア。
 * MIDIバイト列を送り、48kHzステレオ16bitサンプルを取り出す。
 * 呼び出しは単一スレッドから行うこと（コアはスレッドセーフではない）。
 */
object CureSynth {
    init {
        System.loadLibrary("curesynth")
    }

    external fun nativeInit()
    external fun nativeSendMidi(data: ByteArray)
    external fun nativeRender(buffer: ShortArray, frames: Int)

    fun noteOn(channel: Int, note: Int, velocity: Int) =
        nativeSendMidi(byteArrayOf((0x90 or channel).toByte(), note.toByte(), velocity.toByte()))

    fun noteOff(channel: Int, note: Int) =
        nativeSendMidi(byteArrayOf((0x80 or channel).toByte(), note.toByte(), 0))

    fun programChange(channel: Int, program: Int) =
        nativeSendMidi(byteArrayOf((0xC0 or channel).toByte(), program.toByte()))

    fun controlChange(channel: Int, control: Int, value: Int) =
        nativeSendMidi(byteArrayOf((0xB0 or channel).toByte(), control.toByte(), value.toByte()))
}
