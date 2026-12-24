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
 *
 * Some TVs drop a change that has an older number than their text, so of a word typed fast only the first letters arrive. The
 * phone [isBehind] then, and has to [catchUp] once the TV has had the time to tell all it has to.
 */
class TextSync(private val send: (PhoneMessage) -> Unit) {
    var field: TvField? = null
        private set
    private var fieldId = 0
    private var textId = 0
    private val sent = ArrayDeque<Edit>()

    /** What the TV has said last that its text is. */
    private var told = ""

    /** The number of the TV's text that the last change was made for. */
    private var sentFor = 0

    /** This TV has taken a change with an older number, so it drops none. It gets nothing twice: a late one would double the text. */
    private var takesOld = false
    private var resent = 0
    private var actionWaits = false

    /** @param textId of the TV's text it was made for */
    private class Edit(val text: String, val textId: Int)

    /**
     * The TV may have dropped the last change: it has another text, with a newer number than the change had. A Fire TV has no
     * numbers and doesn't tell its text.
     */
    val isBehind get() = !takesOld && sentFor < textId && field.let { it != null && it.known && it.text != told }

    /** Whether there's something to [catchUp] with once neither side has changed anything for a while. */
    val isWaiting get() = isBehind || actionWaits

    /** The connection ended, or nothing on the TV takes text anymore. */
    fun clear() {
        field = null
        fieldId = 0
        textId = 0
        takesOld = false
        forget()
    }

    /** What was typed until now is of no matter anymore. */
    private fun forget() {
        sent.clear()
        resent = 0
        actionWaits = false
    }

    fun onFieldFocused(message: TvMessage.FieldFocused) {
        val current = field
        if (message.inputType != 0) {
            // Said again for the same field, e.g. after its text changed: not a reason to open a keyboard the user has closed
            val same = current?.takeIf { it.known && message.fieldId == fieldId }
            fieldId = message.fieldId
            if (same == null) forget()
            val isEcho = onTold(message.textId, message.text)
            if (same == null || !isEcho) {
                sent.clear()
                field = TvField(
                    same?.number ?: nextNumber(), known = true, message.text, (same?.tvEdits ?: 0) + 1, message.hint, message.inputType,
                    message.imeOptions,
                )
            }
            if (actionWaits) performAction()
        } else {
            fieldId = 0
            textId = 0
            forget()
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
        if (!onTold(message.textId, message.text)) follow(current)
        if (actionWaits) performAction()
    }

    /** The TV's text becomes the phone's. */
    private fun follow(current: TvField) {
        sent.clear()
        field = current.copy(text = told, tvEdits = current.tvEdits + 1)
    }

    /**
     * To be called when the phone [isWaiting] and neither side has changed anything for a while: sends the text once more, now
     * with the number the TV has for its own. A TV that still keeps another one has its way after a few times, e.g. where a
     * field takes no more characters.
     */
    fun catchUp() {
        val current = field ?: return
        if (isBehind && resent < MAX_RESENT) {
            resent++
            // Told again, the old one isn't a change made on the TV
            sent.addFirst(Edit(told, textId))
            replace(told.length, current.text)
        } else {
            if (isBehind) follow(current)
            if (actionWaits) performAction()
        }
    }

    private fun replace(oldLength: Int, text: String) {
        send(PhoneMessage.ReplaceText(fieldId, textId, oldLength, text))
        sentFor = textId
        sent.addLast(Edit(text, textId))
        // A TV that doesn't tell the text back would make this grow without end
        while (sent.size > MAX_SENT) sent.removeFirst()
    }

    /** The user typed: [text] is all of the field's text now. */
    fun setText(text: String) {
        val current = field ?: return
        val old = current.text
        if (text == old) return
        resent = 0
        if (current.known) {
            replace(old.length, text)
        } else {
            val same = old.commonPrefixWith(text).length
            // One per character as the TV sees them: an emoji is two in a String
            repeat(old.codePointCount(same, old.length)) { send(PhoneMessage.DeleteCharacter) }
            if (text.length > same) send(PhoneMessage.InsertText(text.substring(same)))
        }
        field = current.copy(text = text)
    }

    /** The field's own action, e.g. Search. It waits until the TV has all of the text. */
    fun performAction() {
        val current = field ?: return
        actionWaits = isBehind
        if (!actionWaits) send(PhoneMessage.EditorAction(fieldId, textId, current.imeOptions and IME_MASK_ACTION))
    }

    /** A key of the remote moved the TV's focus, so what was typed for an unknown field isn't in front of its cursor anymore. */
    fun onKey() {
        val current = field ?: return
        if (!current.known) field = current.emptied()
    }

    private fun TvField.emptied() = if (text.isEmpty()) this else copy(text = "", tvEdits = tvEdits + 1)

    /** The TV says what its text is now. @return whether that's only what was typed here */
    private fun onTold(newTextId: Int, text: String): Boolean {
        val echoed = sent.filter { it.text == text }
        if (text != told && echoed.isNotEmpty() && echoed.all { it.textId < textId }) takesOld = true
        told = text
        textId = newTextId
        if (echoed.isEmpty()) return text == field?.text
        while (sent.removeFirst().text != text) Unit
        return true
    }

    private var lastNumber = 0

    private fun nextNumber() = ++lastNumber

    private companion object {
        const val MAX_SENT = 100
        const val MAX_RESENT = 3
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
