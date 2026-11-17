package app.sabbaq.core.engine.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Only a package signed by the publisher's key runs; any other byte, or another key's signature, is refused. */
class EngineCodeSignatureTest {
    // The app's public key (config/public-backend.properties ENGINE_CODE_PUBLIC_KEY) and openssl's signature of the
    // SHA-256 of "engine body", as scripts/engine_js/publish_engine.py makes it.
    private val key = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEoMUvIXnqGc2nLWUJjz7Bi8n6B2edk+rtAoV5+65/EUxwVpHLEE5P7IKZKiuZelR40w642edt9hN7DBDEBtZeag=="
    private val sha = "0e45d7b1e4d0859325f3f726cb2104235556c6b6eae04f49883f3bc33d4af2e6"
    private val sig = "MEUCIQDyr3kx3AeRtkUzXuDgrM5IGXHLe/vjBMyK5H4of8zF8QIgHoH3Tfcvs69vcXZKZi3KPGiSvBynedQ7OwwrivwvbvY="
    private val body = "engine body".toByteArray()

    @Test fun the_publisher_s_package_runs() {
        assertNull(EngineCodeSignature.problem(body, sha, sig, key))
    }

    @Test fun anything_else_is_refused() {
        assertEquals("sha256", EngineCodeSignature.problem("engine body!".toByteArray(), sha, sig, key))
        val otherSha = "1" + sha.drop(1)
        assertEquals("sha256", EngineCodeSignature.problem(body, otherSha, sig, key))
        val forged = sig.replaceRange(20, 24, "AAAA")
        assertEquals("signature", EngineCodeSignature.problem(body, sha, forged, key))
        assertEquals("no_key", EngineCodeSignature.problem(body, sha, sig, ""))
    }

    @Test fun the_app_ships_this_key() {
        val props = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.map { java.io.File(it, "config/public-backend.properties") }.first { it.isFile }
        assertEquals(key, props.readLines().first { it.startsWith("ENGINE_CODE_PUBLIC_KEY=") }.substringAfter('='))
    }
}
