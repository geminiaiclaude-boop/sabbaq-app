package app.sabbaq.core.engine.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Only a package signed by the publisher's key runs, under the version and boundary it was signed for; any other byte,
 * another key's signature, a relabelled version, or an older package than the phone already ran is refused.
 */
class EngineCodeSignatureTest {
    // The app's public key (config/public-backend.properties ENGINE_CODE_PUBLIC_KEY) and openssl's signature of
    // EngineCodeSignature.message(3, 1, SHA-256 of "engine body"), as scripts/engine_js/publish_engine.py makes it.
    private val key = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEoMUvIXnqGc2nLWUJjz7Bi8n6B2edk+rtAoV5+65/EUxwVpHLEE5P7IKZKiuZelR40w642edt9hN7DBDEBtZeag=="
    private val sha = "0e45d7b1e4d0859325f3f726cb2104235556c6b6eae04f49883f3bc33d4af2e6"
    private val sig = "MEYCIQD62NgXncT7v+TG1tRUy/x/zRNB7AiT58GdlqJMCQ4cMgIhAMqYz142BNjw4hI3vsikT5YX/Ar3+JZJwcRIjkt/i1xn"
    private val body = "engine body".toByteArray()

    @Test fun the_publisher_s_package_runs() {
        assertNull(EngineCodeSignature.problem(body, 3, 1, sha, sig, key))
    }

    @Test fun anything_else_is_refused() {
        assertEquals("sha256", EngineCodeSignature.problem("engine body!".toByteArray(), 3, 1, sha, sig, key))
        assertEquals("sha256", EngineCodeSignature.problem(body, 3, 1, "1" + sha.drop(1), sig, key))
        assertEquals("signature", EngineCodeSignature.problem(body, 3, 1, sha, sig.replaceRange(20, 24, "AAAA"), key))
        assertEquals("no_key", EngineCodeSignature.problem(body, 3, 1, sha, sig, ""))
    }

    @Test fun the_signature_binds_the_version_and_the_boundary() {
        assertEquals("relabelled as a newer version", "signature", EngineCodeSignature.problem(body, 9, 1, sha, sig, key))
        assertEquals("relabelled for another boundary", "signature", EngineCodeSignature.problem(body, 3, 2, sha, sig, key))
    }

    @Test fun an_older_package_than_the_phone_ran_is_refused() {
        assertEquals("rollback", EngineCodeSignature.rollback(2, floor = 3))
        assertNull(EngineCodeSignature.rollback(3, floor = 3))
        assertNull(EngineCodeSignature.rollback(4, floor = 3))
    }

    @Test fun the_app_ships_this_key() {
        val props = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.map { java.io.File(it, "config/public-backend.properties") }.first { it.isFile }
        assertEquals(key, props.readLines().first { it.startsWith("ENGINE_CODE_PUBLIC_KEY=") }.substringAfter('='))
    }
}
