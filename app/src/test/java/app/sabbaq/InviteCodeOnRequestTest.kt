package app.sabbaq

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The invite code is entered only where the driver goes for it, «الإحالات والمكافآت» (owner, 2026-11-10):
 * a page opened by itself after sign-up covered the trial celebration within a second.
 */
class InviteCodeOnRequestTest {
    @Test fun nothing_opens_the_invite_page_by_itself() {
        val main = File("src/main/java/app/sabbaq/ui/MainActivity.kt").readText()
        assertFalse(main.contains("InviteCodePrompt"))
        assertFalse(File("src/main/java/app/sabbaq/ui/InviteCodePrompt.kt").exists())
    }

    @Test fun the_referrals_page_still_takes_the_code() {
        val referrals = File("src/main/java/app/sabbaq/ui/ReferralsScreen.kt").readText()
        assertTrue(referrals.contains("if (s.canClaim)") && referrals.contains("\"ref-claim-code\"") && referrals.contains("\"ref-claim\""))
    }
}
