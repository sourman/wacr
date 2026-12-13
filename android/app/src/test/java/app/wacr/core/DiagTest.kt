package app.wacr.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagTest {
    @Test fun countsDrainAndReset() {
        Diag.drain()
        Diag.inc("a")
        Diag.inc("a")
        Diag.time("t", 5)
        val m = Diag.drain()
        assertEquals(2L, m["a"])
        assertEquals(1L, m["t.n"])
        assertEquals(5L, m["t.ms"])
        assertTrue(Diag.drain().isEmpty())
        assertEquals("-", Diag.format(emptyMap()))
    }

    @Test fun pathKeyDropsQueryAndTail() {
        assertEquals("/v1/commands", Diag.pathKey("/v1/commands/poll?wait=25"))
        assertEquals("/health", Diag.pathKey("/health/"))
        assertEquals("/", Diag.pathKey(""))
    }

    @Test fun parsesProcStatWithSpacesInName() {
        val line = "123 (wacr commands) S 1 2 3 4 5 6 7 8 9 10 40 2 0 0 20 0 30 0"
        val t = ProcStat.parse(123, line)!!
        assertEquals("wacr commands", t.name)
        assertEquals(42L, t.ticks)
        assertNull(ProcStat.parse(1, "garbage"))
    }

    @Test fun topDeltasGroupsByName() {
        val before = mapOf(1 to ThreadTicks(1, "a", 10), 2 to ThreadTicks(2, "b", 5))
        val after = mapOf(1 to ThreadTicks(1, "a", 15), 2 to ThreadTicks(2, "b", 5), 3 to ThreadTicks(3, "a", 2))
        assertEquals(listOf("a" to 7L), ProcStat.topDeltas(before, after))
    }
}
