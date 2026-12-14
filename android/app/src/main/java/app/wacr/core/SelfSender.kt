package app.wacr.core

/** Just the identity bits of an android Person, so the rule below is unit-testable without Android. */
data class PersonRef(val name: String?, val key: String?)

/**
 * Decides which lines of a MessagingStyle notification the device user wrote.
 *
 * WhatsApp re-posts the notification with the user's own reply appended (inline reply, or a reply sent
 * from a linked device such as WhatsApp Web). Such a line carries either no Person at all or the style's
 * own user Person. Treating it as the contact's message makes the gate forward Ahmed's own words as
 * if the contact had sent them.
 */
object SelfSender {
    const val ME = "You"

    /**
     * [user] is the style's user Person. [stylePersonApi] is true when at least one line in the
     * notification names a Person; a notification where no line has one is the legacy "null sender"
     * form and is never read as self, so a quirk there cannot swallow real inbound messages.
     */
    fun isSelf(person: PersonRef?, user: PersonRef?, stylePersonApi: Boolean): Boolean {
        if (person == null) return stylePersonApi
        if (user == null) return false
        val pk = person.key?.takeIf { it.isNotBlank() }
        val uk = user.key?.takeIf { it.isNotBlank() }
        if (pk != null && uk != null) return pk == uk
        val pn = person.name?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val un = user.name?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return pn == un && (pk == null) == (uk == null)
    }
}
