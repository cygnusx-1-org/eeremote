package org.cygnusx1.eeremote.protocol

/** What a TV offers and a remote uses, as the bits both sides send. */
object Feature {
    const val KEYS = 2
    const val TEXT = 4
    const val VOICE = 8
    const val PUSH_TO_TALK = 16
    const val POWER = 32
    const val VOLUME = 64
    const val FIND_REMOTE = 2048

    const val USED = KEYS or TEXT or VOICE or PUSH_TO_TALK or POWER or VOLUME or FIND_REMOTE
}

enum class KeyAction(val number: Int) { Down(1), Up(2), Press(3) }

/** How the phone introduces itself to the TV. */
data class DeviceInfo(val model: String, val maker: String, val androidVersion: String, val packageName: String, val appVersion: String)

/** The messages the phone sends. The numbers are the protocol's: see docs/PROTOCOL.md. */
object PhoneMessage {
    /** 16 kHz, one channel, 16 bits: [org.cygnusx1.eeremote.remote.Microphone] has to record the same. */
    const val VOICE_SAMPLE_RATE = 16000
    private const val VOICE_CHANNEL_MONO = 16
    private const val VOICE_PCM_16_BIT = 2
    private const val OS_ANDROID = 1
    private const val KEYCODE_DEL = 67

    fun configure(features: Int, device: DeviceInfo) = proto {
        message(1) {
            int(1, features)
            message(2) {
                string(1, device.model)
                string(2, device.maker)
                int(3, OS_ANDROID)
                string(4, device.androidVersion)
                string(5, device.packageName)
                string(6, device.appVersion)
            }
        }
    }

    fun setActive(features: Int) = proto { message(2) { int(1, features) } }

    fun pong(number: Int) = proto { message(9) { int(1, number) } }

    fun key(keyCode: Int, action: KeyAction) = proto {
        message(10) {
            int(1, keyCode)
            int(2, action.number)
        }
    }

    /** Deletes the character before the cursor of a field the TV told nothing about. */
    fun deleteCharacter() = proto { message(20) { int(1, KEYCODE_DEL) } }

    /** Types into a field the TV told nothing about. */
    fun insertText(text: String) = proto { message(21) { message(3) { message(2) { string(3, text) } } } }

    /** Replaces the [oldLength] characters of the TV's field with [text]. */
    fun replaceText(fieldId: Int, textId: Int, oldLength: Int, text: String) = proto {
        message(21) {
            int(1, fieldId)
            int(2, textId)
            message(3) {
                message(2) {
                    int(1, 0)
                    int(2, oldLength)
                    string(3, text)
                }
            }
        }
    }

    /** The field's own action: Search, Go, Done… as [android.view.inputmethod.EditorInfo] numbers them. */
    fun editorAction(fieldId: Int, textId: Int, action: Int) = proto {
        message(21) {
            int(1, fieldId)
            int(2, textId)
            message(3) { message(5) { int(1, action) } }
        }
    }

    fun voiceBegin(session: Int) = proto {
        message(30) {
            int(1, session)
            int(10, VOICE_SAMPLE_RATE)
            int(11, VOICE_CHANNEL_MONO)
            int(12, VOICE_PCM_16_BIT)
        }
    }

    fun voiceChunk(samples: ByteArray) = proto { bytes(31, samples) }

    fun voiceEnd(session: Int) = proto { message(32) { int(1, session) } }

    fun findRemote(start: Boolean) = proto { message(70) { int(1, if (start) 1 else 2) } }
}

/** The messages the TV sends. */
sealed interface TvMessage {
    data class Configure(val features: Int, val model: String, val maker: String) : TvMessage
    data object SetActive : TvMessage
    data class Ping(val number: Int) : TvMessage

    /** Another field, app or text got the focus. [inputType] is 0 where nothing takes text, or where the app didn't tell. */
    data class FieldFocused(
        val fieldId: Int, val textId: Int, val inputType: Int, val imeOptions: Int, val hint: String, val packageName: String, val text: String,
    ) : TvMessage

    data class TextChanged(val textId: Int, val text: String) : TvMessage
    data class VoiceRequested(val session: Int) : TvMessage
    data class VoiceStopped(val session: Int) : TvMessage
    data class ScreenOn(val on: Boolean) : TvMessage
    data class Volume(val level: Int, val max: Int, val muted: Boolean) : TvMessage

    /** Of no use to us, or unknown. */
    data class Other(val field: Int?) : TvMessage

    companion object {
        private const val VOLUME_LEVELS = 2

        fun parse(data: ByteArray): TvMessage {
            val wrapper = ProtoMessage.parse(data)
            val field = wrapper.firstField ?: return Other(null)
            val message by lazy { wrapper.message(field) }
            return when (field) {
                1 -> Configure(message.int(1), message.message(2).string(1), message.message(2).string(2))
                2 -> SetActive
                8 -> Ping(message.int(1))
                20 -> {
                    val editor = message.message(1)
                    val text = message.message(2)
                    FieldFocused(
                        fieldId = editor.int(1), textId = text.int(1), inputType = editor.int(2), imeOptions = editor.int(3),
                        hint = editor.string(10).ifEmpty { editor.string(11) }, packageName = editor.string(12), text = text.string(2),
                    )
                }
                22 -> TextChanged(message.message(2).int(1), message.message(2).string(2))
                30 -> VoiceRequested(message.int(1))
                31 -> VoiceStopped(message.int(1))
                40 -> ScreenOn(message.bool(1))
                // A TV that only steps the volume of something else (e.g. a receiver over HDMI) doesn't know its level
                50 -> if (message.int(4) == VOLUME_LEVELS) Volume(message.int(7), message.int(6), message.bool(8)) else Other(field)
                else -> Other(field)
            }
        }
    }
}
