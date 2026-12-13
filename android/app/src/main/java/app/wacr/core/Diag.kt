package app.wacr.core

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Process-wide diagnostic counters. Increments are lock-free; [drain] swaps the counts out for a
 * periodic summary. Logging only: nothing here changes behavior.
 */
object Diag {
    private val counts = ConcurrentHashMap<String, AtomicLong>()

    fun inc(key: String, by: Long = 1) {
        counts.getOrPut(key) { AtomicLong() }.addAndGet(by)
    }

    /** Add [ms] to "<key>.ms" and bump "<key>.n". */
    fun time(key: String, ms: Long) {
        inc("$key.n")
        inc("$key.ms", ms)
    }

    inline fun <T> timed(key: String, block: () -> T): T {
        val t0 = System.nanoTime()
        try {
            return block()
        } finally {
            time(key, (System.nanoTime() - t0) / 1_000_000)
        }
    }

    /** Counts since the last drain, sorted by key, zero entries dropped. Resets the counters. */
    fun drain(): Map<String, Long> {
        val out = sortedMapOf<String, Long>()
        for ((k, v) in counts) {
            val n = v.getAndSet(0)
            if (n != 0L) out[k] = n
        }
        return out
    }

    fun format(m: Map<String, Long>): String =
        if (m.isEmpty()) "-" else m.entries.joinToString(" ") { "${it.key}=${it.value}" }

    /** Path without query or ids, so counters stay a small fixed set. */
    fun pathKey(path: String): String {
        val p = path.substringBefore('?').trimEnd('/').ifEmpty { "/" }
        return p.split('/').take(3).joinToString("/").take(40)
    }
}

/** One line of /proc/<pid>/task/<tid>/stat reduced to name and CPU ticks (utime+stime). */
data class ThreadTicks(val tid: Int, val name: String, val ticks: Long)

object ProcStat {
    /** Parses "tid (name) S ... utime stime ..." where name may contain spaces or parens. */
    fun parse(tid: Int, line: String): ThreadTicks? {
        val open = line.indexOf('(')
        val close = line.lastIndexOf(')')
        if (open < 0 || close < open) return null
        val name = line.substring(open + 1, close)
        val rest = line.substring(close + 1).trim().split(' ')
        // rest[0] is state (field 3); utime is field 14, stime field 15 -> rest[11], rest[12]
        if (rest.size < 13) return null
        val ut = rest[11].toLongOrNull() ?: return null
        val st = rest[12].toLongOrNull() ?: return null
        return ThreadTicks(tid, name, ut + st)
    }

    /** Per-thread-name tick deltas between two samples, largest first, top [n]. */
    fun topDeltas(before: Map<Int, ThreadTicks>, after: Map<Int, ThreadTicks>, n: Int = 8): List<Pair<String, Long>> {
        val byName = HashMap<String, Long>()
        for ((tid, a) in after) {
            val d = a.ticks - (before[tid]?.ticks ?: 0L)
            if (d > 0) byName[a.name] = (byName[a.name] ?: 0L) + d
        }
        return byName.entries.sortedByDescending { it.value }.take(n).map { it.key to it.value }
    }
}
