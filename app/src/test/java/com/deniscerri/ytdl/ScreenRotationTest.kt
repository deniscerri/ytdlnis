package com.deniscerri.ytdl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What made the app crash when the screen was turned, checked in the sources */
class ScreenRotationTest {
    private val main = File("src/main")
    private val code = File(main, "java").walk().filter { it.extension == "kt" }.map { it.readText() }.toList()

    /** the ids of a layout and of the layouts it includes */
    private fun ids(layout: File): Set<String> {
        val text = layout.readText()
        val own = Regex("""android:id="@\+?id/(\w+)"""").findAll(text).map { it.groupValues[1] }.toSet()
        val included = Regex("""<include[^>]*layout="@layout/(\w+)"""").findAll(text).map { it.groupValues[1] }.toSet()
        return own + included.flatMap { ids(File(main, "res/layout/$it.xml")) }
    }

    @Test
    fun sidewaysLayoutsHaveTheViewsTheCodeUses() {
        // the big tablets' own look: no logo beside the search bar, a drawer in place of the bottom navigation
        val onPurpose = setOf("layout-sw950dp-land/home_toolbar", "layout-sw1240dp-land/home_toolbar", "layout-sw1240dp-land/bottomNavigationView")
        val layouts = File(main, "res").listFiles { f -> f.name.startsWith("layout-") }!!.flatMap { it.listFiles()!!.toList() }
        assertTrue(layouts.isNotEmpty())
        val missing = layouts.flatMap { sideways ->
            val upright = File(main, "res/layout/${sideways.name}")
            (if (upright.exists()) ids(upright) - ids(sideways) else emptySet())
                .filter { id -> code.any { Regex("""\bid\.$id\b""").containsMatchIn(it) } }
                .map { "${sideways.parentFile.name}/$it" }
        }
        assertEquals(emptyList<String>(), missing.filterNot { it in onPurpose })
    }

    @Test
    fun androidCanMakeEveryFragmentAgain() {
        val classes = Regex("""^(?:open )?class (\w+)\s*\(([^{]*?)\)\s*:\s*\w*(?:Fragment|FragmentCompat)\(""", RegexOption.MULTILINE)
        val bad = code.flatMap { classes.findAll(it) }.filter { m ->
            // every constructor argument needs a default value
            Regex("""\bva[lr] \w+\s*:""").findAll(m.groupValues[2]).count() > Regex("""[^=!<>]=[^=]""").findAll(m.groupValues[2]).count()
        }.map { it.groupValues[1] }
        assertEquals(emptyList<String>(), bad)
    }
}
