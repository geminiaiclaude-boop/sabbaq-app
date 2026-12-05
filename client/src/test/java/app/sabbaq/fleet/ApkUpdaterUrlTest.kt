package app.sabbaq.fleet

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit A4-03: the update file comes only from Sabbaq's own release storage. */
class ApkUpdaterUrlTest {
    private val base = "https://rxioktlmecdpuyokyatl.supabase.co"

    @Test fun only_the_release_bucket_of_sabbaqs_project() {
        assertTrue(ApkUpdater.trustedUrl("$base/storage/v1/object/public/releases/sabbaq-2.0.5-20261123.1200.apk", base))
        assertFalse(ApkUpdater.trustedUrl("https://evil.example/storage/v1/object/public/releases/x.apk", base))
        assertFalse(ApkUpdater.trustedUrl("http://rxioktlmecdpuyokyatl.supabase.co/storage/v1/object/public/releases/x.apk", base))
        assertFalse(ApkUpdater.trustedUrl("$base/storage/v1/object/public/support/x.apk", base))
        assertFalse(ApkUpdater.trustedUrl("$base/storage/v1/object/public/releases/x.zip", base))
        assertFalse(ApkUpdater.trustedUrl("https://rxioktlmecdpuyokyatl.supabase.co.evil.example/storage/v1/object/public/releases/x.apk", base))
    }
}
