// Proves an agent-marked APK is still the same signed app (0210): Google's own verifier (apksig, what Android's
// installer runs) accepts both files with the same signer, and the app's own reader finds the slug in the marked one
// and none in the original. Usage: VerifyMarkedApk <original.apk> <marked.apk> <slug>
import app.sabbaq.core.agents.ApkAgentMark
import com.android.apksig.ApkVerifier
import java.io.File
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    val (original, marked, slug) = args
    val a = ApkVerifier.Builder(File(original)).build().verify()
    val b = ApkVerifier.Builder(File(marked)).build().verify()
    fun certs(r: ApkVerifier.Result) = r.signerCertificates.map { it.encoded.contentHashCode() }
    val checks = listOf(
        "original verifies" to a.isVerified,
        "marked verifies" to b.isVerified,
        "marked keeps v2" to (b.isVerifiedUsingV2Scheme || !a.isVerifiedUsingV2Scheme),
        "marked keeps v3" to (b.isVerifiedUsingV3Scheme || !a.isVerifiedUsingV3Scheme),
        "same signer" to (certs(a) == certs(b) && certs(a).isNotEmpty()),
        "slug read back" to (ApkAgentMark.read(marked) == slug),
        "original has no mark" to (ApkAgentMark.read(original) == null),
    )
    checks.forEach { (name, ok) -> println("${if (ok) "OK  " else "FAIL"} $name") }
    if (!b.isVerified) b.errors.forEach { println("  error: $it") }
    exitProcess(if (checks.all { it.second }) 0 else 1)
}
