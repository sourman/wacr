package app.wacr.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AccessibilityWatchTest {
    @Test fun serviceXmlDoesNotSubscribeToContentChanges() {
        val xml = accessibilityXml()
        assertEquals("typeWindowStateChanged", attr(xml, "accessibilityEventTypes"))
        assertEquals("com.whatsapp,com.whatsapp.w4b", attr(xml, "packageNames"))
        assertEquals("10000", attr(xml, "notificationTimeout"))
        assertFalse(attr(xml, "accessibilityFlags").contains("flagRetrieveInteractiveWindows"))
        assertTrue(attr(xml, "accessibilityFlags").contains("flagReportViewIds"))
    }

    private fun attr(xml: String, name: String): String {
        val match = Regex("""android:$name="([^"]*)"""").find(xml)
            ?: error("missing android:$name")
        return match.groupValues[1]
    }

    private fun accessibilityXml(): String {
        val start = System.getProperty("user.dir") ?: error("user.dir is unset")
        var dir: File? = File(start).absoluteFile
        val seen = HashSet<String>()
        while (dir != null && seen.add(dir.absolutePath)) {
            val candidate = File(dir, "src/main/res/xml/accessibility_service.xml")
            if (candidate.isFile) return candidate.readText()
            val nested = File(dir, "app/src/main/res/xml/accessibility_service.xml")
            if (nested.isFile) return nested.readText()
            dir = dir.parentFile
        }
        error("accessibility_service.xml not found from $start")
    }
}
