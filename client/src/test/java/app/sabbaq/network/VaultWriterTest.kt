package app.sabbaq.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Review infra #1: the renewal ignored a failed vault write, and the licence check's write read the refresh token
 * outside any lock, so the vault could end holding a token the renewal had already consumed; the next process start
 * was then refused and the driver signed out.
 */
class VaultWriterTest {
    private class FakeVault {
        val writes = mutableListOf<Pair<String, String>>()
        var failNext = 0
        var saved: Pair<String, String>? = null
        fun store(token: String, device: String): Boolean {
            if (failNext > 0) { failNext--; return false }
            writes += token to device
            saved = token to device
            return true
        }
    }

    @Test fun a_failed_write_is_retried_with_the_newest_token() {
        val fake = FakeVault()
        val writer = VaultWriter(fake::store) { fake.saved = null }
        var field: String? = "T1"
        fake.failNext = 1
        assertFalse(writer.save({ field }, "dev"))
        assertTrue("the failure is remembered", writer.dirty)
        field = "T2"
        assertTrue(writer.retry { field })
        assertEquals("T2" to "dev", fake.saved)
        assertFalse(writer.dirty)
        assertTrue("nothing pending: no write", writer.retry { field })
        assertEquals(1, fake.writes.size)
    }

    @Test fun a_write_racing_a_renewal_ends_with_the_renewed_token() {
        val fake = FakeVault()
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val field = AtomicReference<String?>("T1")
        val writer = VaultWriter({ token, device ->
            if (token == "T1") { inside.countDown(); release.await(5, TimeUnit.SECONDS) }
            fake.store(token, device)
        }) { fake.saved = null }
        val licence = Thread { writer.save({ field.get() }, "dev") }
        licence.start()
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        // The renewal rotates the token while the licence check's write is in flight, then writes its own.
        field.set("T2")
        val renewal = Thread { writer.save({ field.get() }, "dev") }
        renewal.start()
        Thread.sleep(50)
        release.countDown()
        licence.join(5_000); renewal.join(5_000)
        assertEquals("T2" to "dev", fake.saved)
        assertEquals(listOf("T1", "T2"), fake.writes.map { it.first })
    }

    @Test fun a_wipe_drops_a_pending_retry_so_a_signed_out_session_never_comes_back() {
        val fake = FakeVault()
        val writer = VaultWriter(fake::store) { fake.saved = null }
        fake.failNext = 1
        writer.save({ "T1" }, "dev")
        writer.clear()
        assertFalse(writer.dirty)
        writer.retry { "T1" }
        assertNull(fake.saved)
    }

    @Test fun a_store_that_throws_counts_as_a_failed_write() {
        val writer = VaultWriter({ _, _ -> throw IllegalStateException("keystore") }) { }
        assertFalse(writer.save({ "T1" }, "dev"))
        assertTrue(writer.dirty)
    }
}
