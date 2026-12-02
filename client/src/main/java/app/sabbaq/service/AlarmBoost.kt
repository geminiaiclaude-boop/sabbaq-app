package app.sabbaq.service

import android.content.Context
import android.media.AudioManager

/**
 * The alarm stream at full volume for a tone, shared by the accept tone and the excluded-zone warning: the first raise
 * remembers the driver's level, overlapping raises do not overwrite it with the boosted one, and the last release
 * restores it. Each caller holds by its name, so one caller's teardown never cuts another's tone (audit A3-18: the
 * engine's teardown cut a notification accept's tone). The driver's level is kept on disk while raised: a process
 * killed in that second leaves it to [restoreAfterDeath], not the alarm at full volume for good.
 */
object AlarmBoost {
    private var saved = -1
    private val holders = HashMap<String, Int>()
    private const val PREFS = "sabbaq_alarm_boost"
    private const val KEY_SAVED = "saved_level"

    @Synchronized
    fun raise(context: Context, owner: String) {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        if (holders.values.sum() == 0) {
            runCatching {
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                val current = audio.getStreamVolume(AudioManager.STREAM_ALARM)
                if (current < max) {
                    // Kept before the raise, so a kill right after still knows the level to give back: in memory at once and
                    // on disk in order with the later removal, off the main thread (audit 02 I-06: a synchronous write on
                    // every accept tone, while the click retries run on the main thread).
                    prefs(context).edit().putInt(KEY_SAVED, current).apply()
                    audio.setStreamVolume(AudioManager.STREAM_ALARM, max, 0)
                    saved = current
                } else saved = -1
            }.onFailure {
                // Do-not-disturb may refuse the change: nothing was raised, nothing to give back.
                saved = -1
                runCatching { prefs(context).edit().remove(KEY_SAVED).apply() }
            }
        }
        holders[owner] = (holders[owner] ?: 0) + 1
    }

    @Synchronized
    fun release(context: Context, owner: String) {
        val held = holders[owner] ?: return
        if (held <= 1) holders.remove(owner) else holders[owner] = held - 1
        if (holders.values.sum() > 0) return
        restore(context)
    }

    /** [owner]'s holds end now (its teardown); the others' stay. */
    @Synchronized
    fun releaseAll(context: Context, owner: String) {
        if (holders.remove(owner) == null) return
        if (holders.values.sum() == 0) restore(context)
    }

    /** A level left on disk by a process that died while raised goes back (App start). */
    @Synchronized
    fun restoreAfterDeath(context: Context) {
        if (holders.isNotEmpty()) return
        val level = runCatching { prefs(context).getInt(KEY_SAVED, -1) }.getOrDefault(-1)
        if (level < 0) return
        runCatching { context.getSystemService(AudioManager::class.java)?.setStreamVolume(AudioManager.STREAM_ALARM, level, 0) }
        runCatching { prefs(context).edit().remove(KEY_SAVED).apply() }
    }

    private fun restore(context: Context) {
        if (saved >= 0) runCatching { context.getSystemService(AudioManager::class.java)?.setStreamVolume(AudioManager.STREAM_ALARM, saved, 0) }
        saved = -1
        runCatching { prefs(context).edit().remove(KEY_SAVED).apply() }
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
