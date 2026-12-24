package org.cygnusx1.eeremote.remote

import org.cygnusx1.eeremote.protocol.PhoneMessage
import org.cygnusx1.eeremote.protocol.TvMessage

/**
 * What can be typed into on the TV.
 *
 * @param number another one means another field, or the same one focused again
 * @param known false when the TV's app didn't tell about its field: there may be none, so the keyboard is only offered
 * @param tvEdits counts the changes made on the TV, which the phone's text has to follow. Its own changes don't count.
 * @param inputType as [android.view.inputmethod.EditorInfo.inputType], and [imeOptions] too
 */
data class TvField(
    val number: Int, val known: Boolean, val text: String = "", val tvEdits: Int = 0, val hint: String = "", val inputType: Int = 0,
    val imeOptions: Int = 0,
)

/**
 * Keeps the text typed on the phone and the text in the TV's field the same.
 *
 * Every change sends the whole text, so autocorrection and swiped words arrive as they are. The TV tells the text back after
 * each change, late when one types fast. Those echoes are recognized by [sent] and don't touch the phone's text.
 */
class TextSync(private val send: (PhoneMessage) -> Unit) {
    var field: TvField? = null
        private set
    private var fieldId = 0
    private var textId = 0
    private val sent = ArrayDeque<String>()

    /** The connection ended, or nothing on the TV takes text anymore. */
    fun clear() {
        field = null
        fieldId = 0
        textId = 0
        sent.clear()
    }

    fun onFieldFocused(message: TvMessage.FieldFocused) {
        val current = field
        if (message.inputType != 0) {
            // Said again for the same field, e.g. after its text changed: not a reason to open a keyboard the user has closed
            val same = current?.takeIf { it.known && message.fieldId == fieldId }
            fieldId = message.fieldId
            textId = message.textId
            if (same != null && isEcho(message.text)) return
            sent.clear()
            field = TvField(
                same?.number ?: nextNumber(), known = true, message.text, (same?.tvEdits ?: 0) + 1, message.hint, message.inputType, message.imeOptions,
            )
        } else {
            fieldId = 0
            textId = 0
            sent.clear()
            field = when {
                message.packageName in WITHOUT_TEXT -> null
                current != null && !current.known -> current.emptied()
                else -> TvField(nextNumber(), known = false)
            }
        }
    }

    fun onTextChanged(message: TvMessage.TextChanged) {
        val current = field ?: return
        if (!current.known) return
        textId = message.textId
        if (!isEcho(message.text)) {
            sent.clear()
            field = current.copy(text = message.text, tvEdits = current.tvEdits + 1)
        }
    }

    /** The user typed: [text] is all of the field's text now. */
    fun setText(text: String) {
        val current = field ?: return
        val old = current.text
        if (text == old) return
        if (current.known) {
            send(PhoneMessage.ReplaceText(fieldId, textId, old.length, text))
            sent.addLast(text)
            // A TV that doesn't tell the text back would make this grow without end
            if (sent.size > MAX_SENT) sent.removeFirst()
        } else {
            val same = old.commonPrefixWith(text).length
            // One per character as the TV sees them: an emoji is two in a String
            repeat(old.codePointCount(same, old.length)) { send(PhoneMessage.DeleteCharacter) }
            if (text.length > same) send(PhoneMessage.InsertText(text.substring(same)))
        }
        field = current.copy(text = text)
    }

    fun performAction() {
        val current = field ?: return
        send(PhoneMessage.EditorAction(fieldId, textId, current.imeOptions and IME_MASK_ACTION))
    }

    /** A key of the remote moved the TV's focus, so what was typed for an unknown field isn't in front of its cursor anymore. */
    fun onKey() {
        val current = field ?: return
        if (!current.known) field = current.emptied()
    }

    private fun TvField.emptied() = if (text.isEmpty()) this else copy(text = "", tvEdits = tvEdits + 1)

    private fun isEcho(text: String): Boolean {
        val index = sent.indexOf(text)
        if (index < 0) return text == field?.text
        repeat(index + 1) { sent.removeFirst() }
        return true
    }

    private var lastNumber = 0

    private fun nextNumber() = ++lastNumber

    private companion object {
        const val MAX_SENT = 100
        const val IME_MASK_ACTION = 0xFF

        /** Launchers, stores and players that never have a field when they don't tell about one, as Google's remote has them. */
        val WITHOUT_TEXT = setOf(
            "com.android.tv.settings", "com.android.vending", "com.google.android.apps.mediashell", "com.google.android.apps.tv.dreamx",
            "com.google.android.apps.tv.launcherx", "com.google.android.backdrop", "com.google.android.chromecast.chromecastservice",
            "com.google.android.katniss", "com.google.android.leanbacklauncher", "com.google.android.tv.axel",
            "com.google.android.tv.remote.service", "com.google.android.tvlauncher", "com.google.android.videos",
            "com.bydeluxe.d3.android.program.starz", "com.cbs.ca", "com.cbs.ott", "com.kmplayer", "com.nousguide.android.rbtv",
            "com.pbs.video", "com.showtime.standalone", "com.spotify.tv.android", "com.ted.android.tv", "com.vimeo.android.videoapp",
            "com.amazon.amazonvideo.livingroom", "com.disney.disneyplus", "com.hbo.hbonow", "com.hulu.livingroomplus",
            "com.moviesanywhere.goo", "com.nbcuni.nbc.androidtv", "com.peacocktv.peacockandroid", "com.sling",
        )
    }
}
