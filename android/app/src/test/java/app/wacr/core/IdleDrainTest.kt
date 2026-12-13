package app.wacr.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Idle-path policy: no short polls, no fixed retry wake, bursts collapse into one post. */
class IdleDrainTest {
    @Test fun unlockWaitBlocksForTheWholeBudget() {
        var now = 0L
        val waits = mutableListOf<Long>()
        val w = SignalWait(
            clock = { now },
            awaitSignal = { ms ->
                waits.add(ms)
                now += ms
            },
            clear = { false },
        )
        assertFalse(w.awaitClear(60_000))
        assertEquals(listOf(60_000L), waits)
    }

    @Test fun unlockWaitWakesOnceWhenTheScreenClears() {
        var now = 0L
        var open = false
        val waits = mutableListOf<Long>()
        val w = SignalWait(
            clock = { now },
            awaitSignal = { ms ->
                waits.add(ms)
                open = true
                now += 5_000
            },
            clear = { open },
        )
        assertTrue(w.awaitClear(60_000))
        assertEquals(listOf(60_000L), waits)
        assertEquals(5_000L, now)
    }

    @Test fun trailingWakePushesAShortLeftoverAndPullsAFarRetry() {
        val plan = WakePlan()
        assertEquals(500L, plan.decide(null, 500, trailing = true))
        assertEquals(500L, plan.decide(400, 500, trailing = true))
        assertNull(plan.decide(480, 500, trailing = true))
        assertEquals(500L, plan.decide(15_000, 500, trailing = true))
        assertNull(plan.decide(500, 15_000, trailing = false))
        assertEquals(15_000L, plan.decide(20_000, 15_000, trailing = false))
        assertEquals(15_000L, plan.decide(-1, 15_000, trailing = false))
    }

    @Test fun listenerBackoffDoublesAndCaps() {
        assertEquals(30_000L, ListenerReconnect.delayMs(0))
        assertEquals(60_000L, ListenerReconnect.delayMs(1))
        assertEquals(120_000L, ListenerReconnect.delayMs(2))
        assertEquals(ListenerReconnect.MAX_MS, ListenerReconnect.delayMs(20))
        assertEquals(ListenerReconnect.BASE_MS, ListenerReconnect.delayMs(-3))
    }

    @Test fun emptyQueueDoesNotAskForAnotherWake() {
        val q = RetryQueue(MemoryQueueStore(), { 0L })
        assertNull(q.nextDelayMs())
        assertNull(WebhookDrain(q) { true }.drain())
    }

    @Test fun burstOfUnreadChatsIsOnePost() {
        var now = 1_000L
        val q = RetryQueue(MemoryQueueStore(), { now })
        val a = Payload.unread(listOf(chat("Ada", "one"))).toString()
        val b = Payload.unread(listOf(chat("Bea", "two"))).toString()
        q.enqueue(a)
        q.enqueue(b)
        val posted = mutableListOf<String>()
        val delay = WebhookDrain(q) { posted.add(it); true }.drain()
        assertNull(delay)
        assertEquals(0, q.size())
        assertEquals(1, posted.size)
        val body = org.json.JSONObject(posted[0])
        assertEquals("unread", body.getString("event"))
        val chats = body.getJSONArray("chats")
        assertEquals(2, chats.length())
        assertEquals("Ada", chats.getJSONObject(0).getString("who"))
        assertEquals("two", chats.getJSONObject(1).getString("preview"))
        assertEquals("15550001", chats.getJSONObject(0).getString("number"))
    }

    @Test fun singleUnreadBodyIsPostedUnchanged() {
        val q = RetryQueue(MemoryQueueStore(), { 1_000L })
        val body = Payload.unread(listOf(chat("Ada", "one"))).toString()
        q.enqueue(body)
        val posted = mutableListOf<String>()
        WebhookDrain(q) { posted.add(it); true }.drain()
        assertEquals(listOf(body), posted)
    }

    @Test fun wedgeSplitsTheBatchAndAFailedPostWaitsOutBackoff() {
        var now = 5_000L
        val q = RetryQueue(MemoryQueueStore(), { now }, baseDelayMs = 15_000, maxAttempts = 3)
        q.enqueue(Payload.unread(listOf(chat("Ada", "one"))).toString())
        q.enqueue(Payload.wedge("adb down").toString())
        q.enqueue(Payload.unread(listOf(chat("Bea", "two"))).toString())
        val posted = mutableListOf<String>()
        val delay = WebhookDrain(q) { posted.add(it); false }.drain()
        assertEquals(3, posted.size)
        assertEquals("wedge", org.json.JSONObject(posted[1]).getString("event"))
        assertEquals(3, q.size())
        assertEquals(15_000L, delay)
        now += 14_999
        assertEquals(0, q.due().size)
        now += 1
        assertEquals(3, q.due().size)
    }

    @Test fun failedGroupIsOneSaveAndDropsAtTheAttemptCap() {
        var saves = 0
        val store = object : QueueStore {
            private var items: List<QueueItem> = emptyList()
            override fun load() = items
            override fun save(items: List<QueueItem>) {
                saves++
                this.items = items.toList()
            }
        }
        val q = RetryQueue(store, { 0L }, maxAttempts = 1)
        q.enqueue("a")
        q.enqueue("b")
        val afterEnqueue = saves
        assertFalse(q.markFailed(q.due()[0].id))
        q.markFailedAll(q.due().map { it.id })
        assertEquals(0, q.size())
        assertEquals(afterEnqueue + 2, saves)
    }

    @Test fun nextDelayIsTheSoonerItem() {
        var now = 100L
        val q = RetryQueue(MemoryQueueStore(), { now }, baseDelayMs = 1_000)
        val first = q.enqueue("a")
        q.enqueue("b")
        assertTrue(q.markFailed(first.id))
        assertEquals(0L, q.nextDelayMs())
        assertEquals(listOf("b"), q.due().map { it.body })
        assertTrue(q.markFailed(q.due().single().id))
        assertEquals(1_000L, q.nextDelayMs())
        now += 1_000
        assertEquals(0L, q.nextDelayMs())
        assertEquals(2, q.due().size)
    }

    @Test fun accessibilityXmlDoesNotWatchEveryApp() {
        val xml = listOf(
            File("src/main/res/xml/accessibility_service.xml"),
            File("app/src/main/res/xml/accessibility_service.xml"),
        ).firstOrNull { it.isFile }?.readText()
            ?: error("accessibility_service.xml not found from ${File(".").absolutePath}")
        fun attr(name: String) = Regex("""$name="([^"]*)"""").find(xml)?.groupValues?.get(1)
            ?: error("missing $name")
        assertEquals("typeWindowStateChanged", attr("android:accessibilityEventTypes"))
        assertEquals("com.whatsapp,com.whatsapp.w4b", attr("android:packageNames"))
        assertEquals("10000", attr("android:notificationTimeout"))
        assertFalse(attr("android:accessibilityFlags").contains("flagRetrieveInteractiveWindows"))
    }

    private fun chat(who: String, preview: String) = ChatUpdate(
        pkg = "com.whatsapp",
        who = who,
        preview = preview,
        unread = 1,
        group = false,
        chatKey = who,
        lastTime = 1L,
        canReply = true,
        messages = emptyList(),
        number = "15550001",
        jid = "15550001@s.whatsapp.net",
    )
}
