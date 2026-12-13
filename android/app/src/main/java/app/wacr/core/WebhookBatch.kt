package app.wacr.core

import org.json.JSONArray
import org.json.JSONObject

/** One HTTP post and the queue ids it covers. */
data class WebhookPost(val body: String, val ids: List<String>)

/**
 * Turns due queue items into posts. A single unread body is sent unchanged.
 * Consecutive unread bodies become one unread event whose chats stay in enqueue order.
 * Anything else (a wedge, or a body that is not JSON) is its own post and splits the run.
 */
object WebhookBatch {
    fun group(items: List<QueueItem>): List<WebhookPost> {
        val out = ArrayList<WebhookPost>()
        val pending = ArrayList<QueueItem>()
        fun flush() {
            if (pending.isEmpty()) return
            if (pending.size == 1) {
                val only = pending[0]
                out.add(WebhookPost(only.body, listOf(only.id)))
            } else {
                val chats = JSONArray()
                for (item in pending) {
                    unreadChats(item.body)?.forEach { chats.put(it) }
                }
                val body = JSONObject().put("event", "unread").put("chats", chats).toString()
                out.add(WebhookPost(body, pending.map { it.id }))
            }
            pending.clear()
        }
        for (item in items) {
            if (unreadChats(item.body) != null) pending.add(item) else {
                flush()
                out.add(WebhookPost(item.body, listOf(item.id)))
            }
        }
        flush()
        return out
    }

    private fun unreadChats(body: String): List<JSONObject>? = try {
        val o = JSONObject(body)
        if (o.optString("event") != "unread" || o.has("note")) null
        else {
            val arr = o.optJSONArray("chats") ?: return null
            (0 until arr.length()).map { JSONObject(arr.getJSONObject(it).toString()) }
        }
    } catch (_: Exception) {
        null
    }
}

/** Sends every due item, then reports how long until the next one. Null means the queue is idle. */
class WebhookDrain(
    private val queue: RetryQueue,
    private val post: (String) -> Boolean,
) {
    fun drain(): Long? {
        val due = queue.due()
        for (group in WebhookBatch.group(due)) {
            val ok = try {
                post(group.body)
            } catch (_: Exception) {
                false
            }
            if (ok) queue.markOkAll(group.ids) else queue.markFailedAll(group.ids)
        }
        return queue.nextDelayMs()
    }
}
