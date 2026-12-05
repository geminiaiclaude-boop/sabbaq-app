package app.sabbaq

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Audit report 07 (build, CI and scripts): the parts held by the files themselves. */
class AuditReport07Test {
    private fun file(path: String) = File("../$path").readText().replace("\r\n", "\n")

    /** N-05: the shared code's keep rules live once, in the library's consumer rules, which both apps receive. */
    @Test fun n05_shared_keep_rules_are_written_once() {
        assertTrue("consumerProguardFiles(\"consumer-rules.pro\")" in file("client/build.gradle.kts"))
        val shared = file("client/consumer-rules.pro")
        val serializer = "-keepclasseswithmembers class **\$\$serializer { *; }"
        assertTrue(serializer in shared)
        for (app in listOf("app/proguard-rules.pro", "admin/proguard-rules.pro")) {
            val rules = file(app)
            assertFalse(app, serializer in rules)
            assertFalse(app, "-dontwarn okhttp3.internal.platform.**" in rules)
        }
        assertFalse("(app/). R8" in file("admin/proguard-rules.pro"))
    }
}
