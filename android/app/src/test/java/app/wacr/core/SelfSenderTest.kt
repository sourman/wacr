package app.wacr.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfSenderTest {
    private val me = PersonRef("You", null)
    private val mohamed = PersonRef("Mohamed Abbas", null)

    @Test fun nullPersonIsSelfWhenStyleUsesPersons() = assertTrue(SelfSender.isSelf(null, me, true))

    @Test fun nullPersonIsNotSelfInLegacyStyle() = assertFalse(SelfSender.isSelf(null, me, false))

    @Test fun userPersonByNameIsSelf() = assertTrue(SelfSender.isSelf(PersonRef("You", null), me, true))

    @Test fun contactIsNotSelf() = assertFalse(SelfSender.isSelf(mohamed, me, true))

    @Test fun keyWinsOverName() {
        val u = PersonRef("You", "me-key")
        assertTrue(SelfSender.isSelf(PersonRef("Someone", "me-key"), u, true))
        assertFalse(SelfSender.isSelf(PersonRef("You", "other-key"), u, true))
    }

    @Test fun contactNamedLikeUserWithKeyIsNotSelfWhenUserHasNone() =
        assertFalse(SelfSender.isSelf(PersonRef("You", "contact-key"), me, true))

    @Test fun blankNamesAreNeverSelf() = assertFalse(SelfSender.isSelf(PersonRef("", null), PersonRef("", null), true))

    @Test fun noUserPersonMeansNotSelf() = assertFalse(SelfSender.isSelf(mohamed, null, true))
}
