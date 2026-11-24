package app.sabbaq.payments

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review infra #17: a stored receipt reused only for the same photo; a new photo after a refused submit, or «إزالة»,
 * left the old bank receipt in the bucket until the account was deleted.
 */
class ReceiptOrphanTest {
    private var uploads = 0
    private val upload: suspend (ByteArray) -> Result<String> = { uploads++; Result.success("me/$uploads.jpg") }

    @Test fun a_replaced_photo_is_deleted_once() = runBlocking {
        val deleted = mutableListOf<String>()
        val delete: suspend (String) -> Unit = { deleted += it }
        val once = ReceiptOnce()
        assertEquals("me/1.jpg", once.path(byteArrayOf(1), upload, delete).getOrThrow())
        assertEquals("me/2.jpg", once.path(byteArrayOf(2), upload, delete).getOrThrow())
        assertEquals(listOf("me/1.jpg"), deleted)
        once.abandon(delete)
        assertEquals(listOf("me/1.jpg", "me/2.jpg"), deleted)
        once.abandon(delete)
        assertEquals("nothing left to delete", 2, deleted.size)
    }

    @Test fun a_photo_a_request_carries_is_never_deleted() = runBlocking {
        val deleted = mutableListOf<String>()
        val delete: suspend (String) -> Unit = { deleted += it }
        val once = ReceiptOnce()
        once.path(byteArrayOf(1), upload, delete)
        once.committed()
        once.path(byteArrayOf(2), upload, delete)
        once.abandon(delete)
        assertEquals(listOf("me/2.jpg"), deleted)
        assertTrue("me/1.jpg" !in deleted)
    }
}
