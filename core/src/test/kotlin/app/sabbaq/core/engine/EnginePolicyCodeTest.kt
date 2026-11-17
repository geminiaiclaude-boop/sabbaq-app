package app.sabbaq.core.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Schema 10: a policy carries the remote engine's signed package; the phone and the server check it the same way. */
class EnginePolicyCodeTest {
    private val sha = "a".repeat(64)
    private fun parse(body: String) = EnginePolicy.parse(Json.parseToJsonElement("""{"version":5,"body":$body}""").jsonObject)
    private fun errors(body: String) = (parse(body).exceptionOrNull() as EnginePolicy.Invalid).errors

    @Test fun a_package_is_read_with_its_fields() {
        val p = parse("""{"schema":10,"code":{"version":3,"api":1,"url":"https://x.supabase.co/storage/v1/object/public/engine/e3.js","sha256":"$sha","sig":"MEUCIQ+/=","mode":"live"}}""").getOrThrow()
        val c = p.code!!
        assertEquals(3, c.version); assertEquals(1, c.api); assertTrue(c.live)
        assertEquals(null, EnginePolicy.DEFAULT.code)
    }

    @Test fun every_field_is_checked_and_older_schemas_refuse_it() {
        val ok = """{"version":3,"api":1,"url":"https://h/e.js","sha256":"$sha","sig":"QUJD","mode":"shadow"}"""
        assertTrue("schema_needs_10" in errors("""{"schema":9,"code":$ok}"""))
        assertTrue("code:url" in errors("""{"schema":10,"code":${ok.replace("https://h/e.js", "http://h/e.js")}}"""))
        assertTrue("code:url" in errors("""{"schema":10,"code":${ok.replace("https://h/e.js", "https://h/e.exe")}}"""))
        assertTrue("code:sha256" in errors("""{"schema":10,"code":${ok.replace(sha, "XYZ")}}"""))
        assertTrue("code:sig" in errors("""{"schema":10,"code":${ok.replace("QUJD", "not base64!")}}"""))
        assertTrue("code:mode" in errors("""{"schema":10,"code":${ok.replace("shadow", "maybe")}}"""))
        assertTrue("code:api" in errors("""{"schema":10,"code":${ok.replace("\"api\":1", "\"api\":0")}}"""))
        assertTrue("code:keys" in errors("""{"schema":10,"code":{"version":3}}"""))
    }

    @Test fun the_server_has_the_same_limits() {
        val migrations = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "supabase/migrations") }.first { it.isDirectory }
        val sql = migrations.listFiles()!!.filter { it.name.endsWith(".sql") }.sortedBy { it.name }
            .last { "private.engine_policy_spec()" in it.readText() && "select '{" in it.readText() }.readText()
        val spec = Json.parseToJsonElement(sql.substringAfter("private.engine_policy_spec()").substringAfter("select '").substringBefore("'::jsonb")).jsonObject
        val code = spec["code"] as JsonObject
        assertEquals(EnginePolicy.CODE_MODES, (code["modes"] as JsonArray).map { (it as JsonPrimitive).content })
        assertEquals(EnginePolicy.CODE_API, (code["api"] as JsonArray).let { (it[0] as JsonPrimitive).int..(it[1] as JsonPrimitive).int })
        assertEquals(EnginePolicy.CODE_VERSION, (code["version"] as JsonArray).let { (it[0] as JsonPrimitive).int..(it[1] as JsonPrimitive).int })
        assertEquals(EnginePolicy.CODE_MAX_URL, (code["max_url"] as JsonPrimitive).int)
        assertEquals(EnginePolicy.CODE_MAX_SIG, (code["max_sig"] as JsonPrimitive).int)
    }
}
