package app.sabbaq.security

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The release build renames classes and members from the look-alike pools in app/class-dictionary.txt
 * and app/obfuscation-dictionary.txt (reverse-engineering resistance, owner 2026-11-06). R8 reads a
 * pool once at build time, so a single malformed entry would fail the ~40-minute signed CI build, not
 * a local check. This test is that local check: the pools stay wired and every entry stays a legal,
 * unique JVM identifier. It runs with the app module as the working directory (as ReleaseSizeTest does).
 */
class ObfuscationDictionaryTest {
    private val proguard = File("../app/proguard-rules.pro").readText()

    // Java reserved words and literals; a dictionary entry equal to one of these is an illegal name.
    private val reserved = setOf(
        "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const",
        "continue", "default", "do", "double", "else", "enum", "extends", "final", "finally", "float",
        "for", "goto", "if", "implements", "import", "instanceof", "int", "interface", "long", "native",
        "new", "package", "private", "protected", "public", "return", "short", "static", "strictfp",
        "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void",
        "volatile", "while", "true", "false", "null"
    )

    @Test
    fun the_administration_app_uses_the_same_hardening_and_pools() {
        val admin = File("../admin/proguard-rules.pro").readText()
        assertTrue(Regex("""(?m)^-classobfuscationdictionary\s+\.\./app/class-dictionary\.txt\s*$""").containsMatchIn(admin))
        assertTrue(Regex("""(?m)^-obfuscationdictionary\s+\.\./app/obfuscation-dictionary\.txt\s*$""").containsMatchIn(admin))
        // Every other rule of the drivers' app is in the administration's, so neither ships weaker than the other.
        // Whole rules, a rule's { … } block and its continuation lines included (audit 25 M-05: only the «-» lines were
        // compared, so a member kept inside a block could differ unseen); comments and blank lines dropped.
        val rules = { t: String ->
            val out = mutableListOf<String>()
            t.lines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.forEach { line ->
                if (line.startsWith("-") || out.isEmpty()) out += line else out[out.size - 1] = out.last() + " " + line
            }
            out.map { it.replace(Regex("""\s+"""), " ") }.filter { "dictionary" !in it }.toSet()
        }
        // The drivers' rules name nothing of the administration (M-05).
        assertTrue("the drivers' keep rules name no administration class", !Regex("""(?i)\badmin""").containsMatchIn(proguard))
        // The drivers' app keeps the names of its own engine service and remote engine, which the administration app does not have.
        val driverOnly = setOf("-keepnames class app.sabbaq.service.engine.** { *; }", "-keepnames class app.sabbaq.service.SabbaqA11yService { *; }",
            "-keepnames class app.sabbaq.fleet.RemoteEngine* { *; }")
        // The administration app ships no push library, whose parents the shared code's PushSetup names (audit 05 I-01).
        // It also hides its file names (audit 18 H3); the drivers' app keeps them so an engine error reaches the
        // administration readable without the mapping file (ErrorWhereTest).
        val adminOnly = setOf("-dontwarn com.google.firebase.**", "-renamesourcefileattribute SourceFile")
        assertEquals(rules(proguard) - driverOnly, rules(admin) - adminOnly)
    }

    @Test
    fun both_pools_are_wired_into_the_release_build() {
        assertTrue("keep -classobfuscationdictionary class-dictionary.txt in app/proguard-rules.pro",
            Regex("""(?m)^-classobfuscationdictionary\s+class-dictionary\.txt\s*$""").containsMatchIn(proguard))
        assertTrue("keep -obfuscationdictionary obfuscation-dictionary.txt in app/proguard-rules.pro",
            Regex("""(?m)^-obfuscationdictionary\s+obfuscation-dictionary\.txt\s*$""").containsMatchIn(proguard))
    }

    @Test
    fun class_pool_entries_are_legal_unique_identifiers() = assertPoolIsValid("class-dictionary.txt")

    @Test
    fun member_pool_entries_are_legal_unique_identifiers() = assertPoolIsValid("obfuscation-dictionary.txt")

    private fun assertPoolIsValid(name: String) {
        val entries = File("../app", name).readLines().filter { it.isNotBlank() }
        assertTrue("$name must not be empty, or R8 falls back to its own names", entries.isNotEmpty())
        val identifier = Regex("""^[A-Za-z_$][A-Za-z0-9_$]*$""")
        for (entry in entries) {
            assertTrue("$name has an illegal identifier '$entry'", identifier.matches(entry))
            assertTrue("$name has a reserved word '$entry'", entry !in reserved)
        }
        assertEquals("$name has duplicate entries", entries.size, entries.toSet().size)
    }
}
