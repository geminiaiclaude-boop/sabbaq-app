package app.sabbaq.core.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Audit 10 UPG-13: the phone can run the accept cycle on the remote package's machine; the phone's own cycle by default. */
class CycleMachineTest {
    private fun parse(body: String) = EnginePolicy.parse(Json.parseToJsonElement("""{"version":2,"body":$body}""") as JsonObject)
    private fun repo(path: String) = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, path) }.first { it.exists() }
        .readText().replace("\r\n", "\n")

    @Test fun the_policy_key() {
        assertEquals(TapRules.CYCLE_PHONE, TapRules().cycle)
        assertEquals(TapRules.CYCLE_MACHINE, parse("""{"schema":14,"tap":{"cycle":"machine"}}""").getOrThrow().tap.cycle)
        assertTrue((parse("""{"schema":13,"tap":{"cycle":"machine"}}""").exceptionOrNull() as EnginePolicy.Invalid).errors.contains("schema_needs_14"))
        assertTrue((parse("""{"schema":14,"tap":{"cycle":"js"}}""").exceptionOrNull() as EnginePolicy.Invalid).errors.contains("tap:cycle"))
        // A package goes without it: only the phone chooses whose cycle runs.
        assertFalse("cycle" in EnginePolicy.forPackage("""{"version":2,"body":{"schema":14,"tap":{"cycle":"machine"}}}""", 13))
    }

    @Test fun the_phone_runs_the_same_machine() {
        val remote = repo("client/src/main/java/app/sabbaq/service/engine/EngineHostRemote.kt")
        val host = repo("client/src/main/java/app/sabbaq/service/engine/EngineHost.kt")
        assertTrue("localCycle.handle(input)" in remote)
        assertTrue("app.sabbaq.core.engine.remote.AcceptHost({ config() })" in host)
        // Every place that asks whether a machine runs the cycle asks the one function, never the package alone.
        assertEquals(1, Regex("""RemoteEngine\.hosts\b""").findAll(host).count())
        assertEquals(1, Regex("""RemoteEngine\.hosts\b""").findAll(remote).count())
        assertTrue("val hosts = cycleHosted()" in host)
    }
}
