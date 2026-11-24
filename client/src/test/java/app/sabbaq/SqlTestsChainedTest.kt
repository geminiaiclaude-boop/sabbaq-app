package app.sabbaq

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every database test runs: named by CI and the local runner, or chained with \ir (audit A8-08: four never ran). */
class SqlTestsChainedTest {
    @Test
    fun everySqlTestFileIsRun() {
        val tests = File("../supabase/tests")
        val chained = tests.listFiles()!!.filter { it.name.endsWith(".sql") }
            .flatMap { f -> Regex("""^\\ir\s+(\S+)""", RegexOption.MULTILINE).findAll(f.readText()).map { it.groupValues[1] }.toList() }
            .toSet()
        val named = File("../scripts/test_database_local.sh").readText() + File("../.github/workflows/build-apk.yml").readText()
        val orphans = tests.listFiles()!!.map { it.name }.filter { it.endsWith("_test.sql") }
            .filter { it !in chained && !named.contains(it) }
        assertTrue("SQL test files no runner reaches: $orphans", orphans.isEmpty())
    }
}
