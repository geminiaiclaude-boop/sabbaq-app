package app.sabbaq.fleet

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The restart backoff asks Android for exact alarms (KeepAlive.restartWithBackoff); without the permission in the
 * manifest canScheduleExactAlarms() is false on Android 12+ and every restart fell back to an inexact alarm, minutes
 * late. Owner, 2026-11-13: USE_EXACT_ALARM (granted from 13) and SCHEDULE_EXACT_ALARM up to 12L (granted there).
 */
class ExactAlarmPermissionTest {
    @Test fun exact_alarms_are_declared_where_keep_alive_asks_for_them() {
        val keepAlive = File("src/main/java/app/sabbaq/fleet/KeepAlive.kt").readText()
        if ("canScheduleExactAlarms" !in keepAlive) return
        val manifest = File("../app/src/main/AndroidManifest.xml").readText()
        assertTrue("USE_EXACT_ALARM", Regex("""<uses-permission\s+android:name="android\.permission\.USE_EXACT_ALARM"\s*/>""").containsMatchIn(manifest))
        assertTrue("SCHEDULE_EXACT_ALARM up to API 32",
            Regex("""<uses-permission\s+android:name="android\.permission\.SCHEDULE_EXACT_ALARM"\s+android:maxSdkVersion="32"\s*/>""").containsMatchIn(manifest))
        assertTrue("the inexact fallback stays", "setAndAllowWhileIdle" in keepAlive)
    }
}
