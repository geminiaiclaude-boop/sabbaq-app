package app.sabbaq.agents

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import app.sabbaq.Settings
import app.sabbaq.core.agents.ApkAgentMark
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Which marketing agent brought this install (0210), with no code from the driver: the APK downloaded from the agent's
 * link carries the agent in its signing block (ApkAgentMark), and an install from Google Play carries it in the store's
 * install referrer («agent=<slug>»). Read once, at the first launch, off the main thread; reported with a random install
 * id before any account (agent_install), then tied to the account once it exists (agent_attach, SupabaseClient).
 * Nothing here can stop or slow the app: every step is caught, bounded, and retried later.
 */
object AgentLink {
    const val NONE = "none"
    const val FOUND = "found"
    const val REPORTED = "reported"
    const val DONE = "done"

    private const val PLAY = "com.android.vending"
    private const val REFERRER_SERVICE = "com.google.android.finsky.externalreferrer.GetInstallReferrerService"
    private const val REFERRER_ACTION = "com.google.android.finsky.BIND_GET_INSTALL_REFERRER_SERVICE"
    private const val REFERRER_DESCRIPTOR = "com.google.android.finsky.externalreferrer.IGetInstallReferrerService"

    /** First launch (and every launch until the install is reported): read the source once, keep it, report it. */
    fun onLaunch(context: Context) {
        val app = context.applicationContext
        Thread({
            runCatching {
                if (Settings.agentState == null) {
                    val apk = ApkAgentMark.read(app.applicationInfo.sourceDir)
                    val play = if (apk == null && installedFromPlay(app)) ApkAgentMark.fromReferrer(playReferrer(app)) else null
                    val slug = apk ?: play
                    if (slug == null) { Settings.agentState = NONE; return@runCatching }
                    Settings.agentSlug = slug
                    Settings.agentChannel = if (apk != null) "apk" else "play"
                    Settings.agentInstallId = UUID.randomUUID().toString()
                    Settings.agentState = FOUND
                }
                if (Settings.agentState == FOUND) report()
            }
        }, "sabbaq-agent-link").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /** The install, reported before any account (anonymous, bounded by the server). */
    fun report(): Boolean {
        val slug = Settings.agentSlug ?: return false
        val id = Settings.agentInstallId ?: return false
        val ok = app.sabbaq.network.SupabaseClient.agentInstall(slug, id, Settings.agentChannel ?: "apk")
        if (ok == true) Settings.agentState = REPORTED
        // The server answered «no» (an unknown or inactive link): nothing to tie, ever. A busy network («limited»)
        // answers null and is asked again at the next launch or sign-in.
        if (ok == false) Settings.agentState = DONE
        return ok == true
    }

    /** The install id to tie to the account now, or null when there is none waiting. */
    fun pendingInstallId(): String? = Settings.agentInstallId.takeIf { Settings.agentState == REPORTED || Settings.agentState == FOUND }

    /** The server's answer to the tie: done once it is made or refused for good; kept for a later try otherwise. */
    fun attached(ok: Boolean, final: Boolean) {
        if (ok || final) Settings.agentState = DONE
    }

    private fun installedFromPlay(context: Context): Boolean = runCatching {
        val pm = context.packageManager
        val installer = if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(context.packageName).installingPackageName
            else @Suppress("DEPRECATION") pm.getInstallerPackageName(context.packageName)
        installer == PLAY
    }.getOrDefault(false)

    /**
     * Google Play's install referrer, by its own service (what the Install Referrer library binds to), without the
     * library: one call, five seconds at most, the binding released after.
     */
    private fun playReferrer(context: Context): String? {
        val latch = CountDownLatch(1)
        var referrer: String? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                runCatching {
                    val data = Parcel.obtain()
                    val reply = Parcel.obtain()
                    try {
                        data.writeInterfaceToken(REFERRER_DESCRIPTOR)
                        data.writeInt(1)
                        Bundle().apply { putString("package_name", context.packageName) }.writeToParcel(data, 0)
                        service?.transact(1, data, reply, 0)
                        reply.readException()
                        if (reply.readInt() != 0) referrer = Bundle.CREATOR.createFromParcel(reply).getString("install_referrer")
                    } finally {
                        data.recycle()
                        reply.recycle()
                    }
                }
                latch.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName?) { latch.countDown() }
        }
        val intent = Intent(REFERRER_ACTION).setComponent(ComponentName(PLAY, REFERRER_SERVICE))
        val bound = runCatching { context.bindService(intent, connection, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (!bound) return null
        latch.await(5, TimeUnit.SECONDS)
        runCatching { context.unbindService(connection) }
        return referrer
    }
}
