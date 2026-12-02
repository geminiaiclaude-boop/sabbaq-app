package app.sabbaq.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Audit report 02 (2026-11-24): the wiring of the phone's services, held on the source as the project's wiring tests do. */
class AuditReport02Test {
    private fun src(path: String) = app.sabbaq.SplitSources.read(sequenceOf(File("src/main/java/$path"), File("client/src/main/java/$path")).first { it.exists() })

    /** H-02: the zone warm-up's lock is released whatever the wait's timeout did. */
    @Test fun h02_the_warm_up_lock_is_never_left_held() {
        val warm = src("app/sabbaq/service/zones/ZoneWarmer.kt")
        assertTrue("acquired as a flag inside the wait", "withTimeoutOrNull(WAIT_MS) { lock.lock(); locked = true }" in warm)
        assertFalse("not as the wait's result, which a late timeout drops", "withTimeoutOrNull(WAIT_MS) { lock.lock(); true }" in warm)
    }

    /** H-04: Sabbaq's own window takes a coordinate touch only during the live accept test, and never a key. */
    @Test fun h04_sabbaqs_own_screens_take_no_engine_touch() {
        val h = (src("app/sabbaq/service/engine/EngineHost.kt") + "\n" + src("app/sabbaq/service/engine/EngineHostRemote.kt"))
        assertTrue("(allowSelf && it == service.packageName)" in h)
        assertTrue("if (pkg == service.packageName) return if (app.sabbaq.service.LiveAcceptTest.isArmed()) x to y else null" in h)
        assertTrue("\"global\" -> if (rideAppInFront(allowSelf = false)" in h)
    }

    /** H-05: the root shell is killed before its pipes are touched, reads are bounded, a late root grant is retried. */
    @Test fun h05_the_root_shell_never_hangs_its_thread() {
        val r = src("app/sabbaq/service/engine/RootShell.kt")
        val close = r.substringAfter("private fun close()").substringBefore("\n    }")
        assertTrue(close.indexOf("destroyForcibly") < close.indexOf("input?.close()"))
        assertFalse("no «exit» written to a hung shell", "input?.write(\"exit" in close)
        assertTrue("MAX_OUTPUT_CHARS" in r)
        assertTrue("(losses > 0 || app.sabbaq.Settings.rootGranted)" in r)
    }

    /** H-06: a restore waiting for the network neither hides the running state nor holds the steps that need no licence. */
    @Test fun h06_the_restore_wait_holds_nothing_else() {
        val k = (src("app/sabbaq/service/KeeperService.kt") + "\n" + src("app/sabbaq/service/KeeperNotifications.kt"))
        val before = k.substringAfter("if (resuming) {").substringBefore("val restored = restoreWithRetry()")
        assertTrue("registerNetworkCallback()" in before)
        assertTrue("checkAccessibility()" in before)
        assertTrue("Settings.isActive = true" in before)
        assertTrue("the network's return wakes the restore", "withTimeoutOrNull(backoff) { restoreWake.receive() }" in k)
        assertTrue("restoreWake.trySend(Unit)" in k)
    }

    /** H-07: no call into the speech service on the main thread can end the process. */
    @Test fun h07_speech_failures_never_end_the_process() {
        val v = src("app/sabbaq/voice/VoiceAnnouncer.kt")
        assertTrue("main.post { spoken { speak(kind, text, test = false) } }" in v)
        assertTrue("main.post { spoken { speak(VoiceKind.Status, VoiceLines.TEST, test = true) } }" in v)
        assertTrue("main.post { spoken { onEngineStarted(status) } }" in v)
        assertTrue("val r = Runnable { spoken { cutoffs.remove(id); if (id in speaking) finished(id) } }" in v)
        assertTrue("main.post { spoken {\n" in v.replace("\r\n", "\n"))
    }

    /** H-08: what follows an accept asks the gate again, and the watched trip-mode app reaches the package alone. */
    @Test fun h08_after_the_accept_the_gate_still_holds() {
        val t = src("app/sabbaq/service/engine/TripModeRunner.kt")
        assertTrue("if (!allowed()) { finish(run, other, false); return }" in t)
        assertTrue("if (!allowed()) { comeBack(run, other, false, 0); return }" in t)
        val h = (src("app/sabbaq/service/engine/EngineHost.kt") + "\n" + src("app/sabbaq/service/engine/EngineHostRemote.kt"))
        assertTrue("allowed = { allowed() })" in h)
        assertTrue("!allowed() -> Unit" in h)
        assertTrue("accepted != null && allowed() && config().tripModeEnabled" in h)
        val watched = h.substringAfter("fun onWatchedEvent(").substringBefore("\n    }")
        assertTrue("if (hosting() && allowed()) hostEvent(event)" in watched)
        assertFalse("the phone's own cycle never reads it", "bookRootRead" in watched)
        assertTrue("host.onWatchedEvent(event)" in src("app/sabbaq/service/SabbaqA11yService.kt"))
    }

    /** M-01: the keeper's three triggers never run two licence checks at once. */
    @Test fun m01_one_licence_check_at_a_time() {
        val k = (src("app/sabbaq/service/KeeperService.kt") + "\n" + src("app/sabbaq/service/KeeperNotifications.kt"))
        val check = k.substringAfter("private suspend fun checkStillAllowed(): Boolean {").substringBefore("private suspend fun checkLicenceOnce()")
        assertTrue("if (checkInFlight) return true" in check)
        assertTrue("finally { checkInFlight = false }" in check)
    }

    /** M-02: a refused restart keeps a running keeper, and a foreground start on its way is never stopped from outside. */
    @Test fun m02_no_stop_races_a_foreground_start() {
        val k = (src("app/sabbaq/service/KeeperService.kt") + "\n" + src("app/sabbaq/service/KeeperNotifications.kt"))
        val refused = k.substringAfter("private fun refusedStart(").substringBefore("stopSelf(startId)")
        assertTrue(refused.indexOf("if (isRunning)") < refused.indexOf("Settings.isActive = false"))
        assertFalse("both catches go through refusedStart", "\"keeper_start_refused:security\"" in k)
        val f = src("app/sabbaq/service/FloatingControlService.kt")
        assertTrue("if (!needed && startPending && !isRunning) return" in f)
        assertTrue("if (wanted == false || !Settings.floatingBubble || KeeperService.isRunning)" in f)
    }

    /** M-03: the package's screens are let go when idle or when the gate ends its waits; the reader takes its own source. */
    @Test fun m03_the_packages_screens_are_not_kept() {
        val h = (src("app/sabbaq/service/engine/EngineHost.kt") + "\n" + src("app/sabbaq/service/engine/EngineHostRemote.kt"))
        assertTrue("main.postDelayed(releaseIdleHost, HOST_IDLE_RELEASE_MS)" in h)
        assertTrue("if (hostTimers.isEmpty()) releaseHostScreens() else" in h)
        assertTrue("clearHostTimers()\n            releaseHostScreens()" in h.replace("\r\n", "\n"))
        assertTrue("\"source\" -> source" in h)
        assertFalse("\"source\" -> hostSource" in h)
    }

    /** M-04: no PackageManager call in trace(), and the decision stores encode and write off the caller's thread. */
    @Test fun m04_the_main_thread_does_no_store_work() {
        val t = src("app/sabbaq/telemetry/TelemetryRepository.kt")
        assertTrue("toEvent(id, emission, score, latencyMs, observedAt, withTargetVersion = false)" in t)
        assertTrue("next.copy(targetAppVersion = installedVersion(next.provider))" in t)
        for (store in listOf("app/sabbaq/stats/OfferDecisionLogStore.kt", "app/sabbaq/stats/OfferStatsStore.kt")) {
            val s = src(store)
            assertTrue(store, "writer.submit(lock" in s)
            assertTrue("a clear drops the writes on their way: $store", "writer.cancel()" in s)
        }
    }

    /** M-05: the driver's position is watched only while the engine may tap, and asked again without a settings save. */
    @Test fun m05_location_follows_monitoring() {
        val z = src("app/sabbaq/service/zones/ZoneServices.kt")
        assertTrue("if (config.zoneStageOn && engineOn && hasPermission(context)) start() else stop()" in z)
        val h = (src("app/sabbaq/service/engine/EngineHost.kt") + "\n" + src("app/sabbaq/service/engine/EngineHostRemote.kt"))
        assertTrue("runCatching { locationTracker.update(config(), allowed()) }" in h)
        assertTrue("main.postDelayed(this, LOCATION_CHECK_MS)" in h)
    }

    /** M-06: the tile's PendingIntent is its own, not the keeper's notification's. */
    @Test fun m06_the_tile_never_rewrites_another_pending_intent() {
        val m = src("app/sabbaq/service/MonitoringTileService.kt")
        assertTrue("PendingIntent.getActivity(this, TILE_REQUEST, intent," in m)
        assertTrue("if (intent.action == null) intent.action = TILE_OPEN" in m)
    }

    /** M-07: a notification decision is registered and scheduled together, and a lost listener keeps none. */
    @Test fun m07_waiting_decisions_are_never_orphaned() {
        val n = src("app/sabbaq/service/SabbaqNotificationService.kt").replace("\r\n", "\n")
        assertTrue("waitingDecisions[key] = r\n            main.postDelayed(r, graceMs)" in n)
        assertTrue("main.post { waitingDecisions.clear() }" in n)
    }

    /** M-08: an old accessibility service's end leaves the new one's listeners and connected state alone. */
    @Test fun m08_only_the_current_service_clears_shared_state() {
        val a = src("app/sabbaq/service/SabbaqA11yService.kt")
        val d = a.substringAfter("override fun onDestroy()")
        val guard = d.indexOf("if (current) {")
        assertTrue(guard in 0 until d.indexOf("EnginePolicyRepository.onChange = null"))
        assertTrue(guard < d.indexOf("TelemetryRepository.serviceConnected = false"))
        // The alert now waits out a rebind (audit 32-05): judged by A11yBindingMonitor after its settle time.
        assertTrue("if (current && Settings.monitoringWanted) runCatching { A11yBindingMonitor.lostSoon(this) }" in d)
    }

    /** M-09: a resume needs a proven range, the map is replaced in one rename, and a state is kept only with its file. */
    @Test fun m09_map_and_city_files_are_never_lost_or_stale() {
        val m = src("app/sabbaq/service/maps/MapPackStore.kt").replace("\r\n", "\n")
        assertTrue("it.endsWith(\"/${'$'}{pack.bytes}\") } == true" in m)
        assertTrue("if (part.renameTo(file)) return file\n                file.delete()" in m)
        assertTrue("if (runCatching { FileWrites.writeAtomic(file, fresh) }.getOrDefault(false)) p.edit().putLong(manifestAtKey()" in m)
        val c = src("app/sabbaq/service/zones/CityIndexStore.kt")
        assertTrue("if (written) saveNamesState(" in c)
        assertTrue("if (written) saveDistrictsState(" in c)
    }

    /** M-10: the accept-time lookup takes the nearest point and keeps «not found»; an address that failed every try waits. */
    @Test fun m10_lookups_agree_and_do_not_repeat() {
        val z = src("app/sabbaq/service/zones/ZoneServices.kt")
        val now = z.substringAfter("suspend fun resolveNow(").substringBefore("private suspend fun nominatim(")
        assertTrue("if (ZoneStore.knownNotFound(text)) return@withContext null" in now)
        assertTrue("if (answer.serverSaidNone) { ZoneStore.finishNotFound(text); return@withContext null }" in now)
        assertTrue("points.minByOrNull" in now)
        assertFalse("\n        points.firstOrNull()\n    }" in now.replace("\r\n", "\n"))
        assertTrue("gaveUp[text] = android.os.SystemClock.elapsedRealtime()" in z)
        assertTrue("if (android.os.SystemClock.elapsedRealtime() - at < GAVE_UP_MS) return" in z)
    }

    /** M-11: a deleted account's traces never outlive it, and «send now» sends what is still in memory. */
    @Test fun m11_outgoing_is_cleared_and_drained() {
        val t = src("app/sabbaq/telemetry/TelemetryRepository.kt")
        val clear = t.substringAfter("fun clearForAccountDeletion()").substringBefore("fun flushNow()")
        assertTrue("outgoing.clear()" in clear)
        assertTrue("if (next.correlationId == id)" in t)
        assertTrue("drainOutgoing()\n            drainCounters()\n            heartbeat()" in t.replace("\r\n", "\n"))
    }

    /** M-12: the keeper judges the paid period by the gate's clock; a clock set back keeps today's counts. */
    @Test fun m12_one_clock_and_no_lost_day() {
        val k = (src("app/sabbaq/service/KeeperService.kt") + "\n" + src("app/sabbaq/service/KeeperNotifications.kt"))
        assertFalse("KeeperLicense.unconfirmed(restored, Settings.subscriptionEndsAtMs, System.currentTimeMillis())" in k)
        assertTrue("KeeperLicense.unconfirmed(answer, Settings.subscriptionEndsAtMs, EngineGate.licenceNow())" in k)
        assertTrue("date <= today.plusDays(1)" in src("app/sabbaq/stats/OfferStatsStore.kt"))
        val d = src("app/sabbaq/stats/OfferDecisionLogStore.kt")
        assertTrue("it.timestampEpochMs <= System.currentTimeMillis() + CLOCK_SLACK_MS" in d)
        assertTrue("entries = entries.takeLast(fit)" in d)
    }

    /** M-13: one accessibility check for the app, which follows the master switch. */
    @Test fun m13_one_accessibility_check() {
        val p = src("app/sabbaq/telemetry/DeviceHealthProbe.kt")
        assertTrue("getEnabledAccessibilityServiceList" in p)
        assertTrue("AndroidSettings.Secure.ACCESSIBILITY_ENABLED" in p)
        assertTrue("DeviceHealthProbe.accessibilityEnabled(context)" in src("app/sabbaq/service/A11yLostAlert.kt"))
        assertTrue("DeviceHealthProbe.accessibilityEnabled(this)" in (src("app/sabbaq/service/KeeperService.kt") + "\n" + src("app/sabbaq/service/KeeperNotifications.kt")))
    }

    /** M-14: a sentence's cut-off counts from its start, and a missing voice binds no engine with every sentence. */
    @Test fun m14_voice_cutoff_and_missing_voice() {
        val v = src("app/sabbaq/voice/VoiceAnnouncer.kt")
        assertTrue("armCutoff(it, UTTERANCE_MAX_MS)" in v.substringAfter("override fun onStart("))
        assertTrue("armCutoff(id, UTTERANCE_MAX_MS * speaking.size)" in v)
        assertTrue("if (!test && !engineReady && voiceMissingFor == app.sabbaq.LocaleManager.isArabic()) return" in v)
        assertTrue("voiceMissingFor = null" in v.substringAfter("fun probe()"))
    }

    /** F-01: the Overpass servers that lost the race are disconnected, not left downloading. */
    @Test fun f01_losing_servers_are_disconnected() {
        val z = src("app/sabbaq/service/zones/ZoneWarmer.kt")
        val first = z.substringAfter("internal suspend fun overpassFirst(").substringBefore("private suspend fun reverseRoads(")
        // Every connection, one opened after the winner too (audit 29 M-10: OpenConnections).
        assertTrue("open.close()" in first)
        assertTrue("if (closed) runCatching { call.cancel() }" in z)
        assertTrue("post(url, body, budgetMs.toInt(), open)" in first)
    }

    /** F-02: a wall clock set back holds no check, and a trip notice in the send's millisecond proves the accept. */
    @Test fun f02_clock_set_back() {
        assertTrue("ElapsedGate.due(lastCheck, now, 10 * 60_000L)" in src("app/sabbaq/service/zones/CityIndexStore.kt"))
        assertTrue("in 0 until MapPacks.MANIFEST_TTL_MS" in src("app/sabbaq/service/maps/MapPackStore.kt"))
        assertTrue(NotificationProof.byNotification("Current Ride", 1_000L, 1_000L, tripBefore = false, titles = listOf("Current Ride")))
    }

    /** F-03: a watchdog start Android refused is traced and told once a day; the notice says what the tap leads to. */
    @Test fun f03_refused_watchdog_start_is_not_silent() {
        val w = src("app/sabbaq/receiver/WatchdogReceiver.kt")
        assertTrue("KeeperService.resumeOrWhy(context)?.let { why ->" in w)
        assertTrue("BootStartAlert.showForWatchdog(context, why)" in w)
        val b = src("app/sabbaq/service/BootStartAlert.kt")
        assertTrue("if (last != 0L && now - last in 0 until DAY_MS) return" in b)
        assertTrue("\"no_session\" ->" in b && "\"no_disclosure\" ->" in b)
    }

    /** F-04: only a keeper that really runs counts as a start. */
    @Test fun f04_a_refused_start_is_no_start() {
        val s = src("app/sabbaq/Settings.kt")
        val wanted = s.substringAfter("var monitoringWanted: Boolean").substringBefore("var reminderStartToken")
        assertFalse("lastMonitoringStartedAtMs =" in wanted)
        assertTrue("if (!isRunning) Settings.lastMonitoringStartedAtMs = System.currentTimeMillis()" in (src("app/sabbaq/service/KeeperService.kt") + "\n" + src("app/sabbaq/service/KeeperNotifications.kt")))
    }

    /** F-05: a rejection is explained with the config that decided it. */
    @Test fun f05_rejection_note_uses_the_deciding_config() {
        val rejected = src("app/sabbaq/service/SabbaqA11yService.kt").substringAfter("override fun onRejected(").substringBefore("RejectionInsight.localNote")
        assertTrue("val config = FleetRepository.effectiveConfig(Settings.engineConfig)" in rejected)
    }

    /** F-06: a language change rewrites both services' ongoing notifications. */
    @Test fun f06_notifications_follow_the_language() {
        val l = src("app/sabbaq/LocaleManager.kt")
        assertTrue("KeeperService.languageChanged()" in l && "FloatingControlService.languageChanged()" in l)
        assertTrue("service.updateNotification()" in (src("app/sabbaq/service/KeeperService.kt") + "\n" + src("app/sabbaq/service/KeeperNotifications.kt")))
    }

    /** F-07: a crash record is marked sent only once queued, and two crashing threads never share the temp file. */
    @Test fun f07_crash_record_is_never_lost() {
        val t = src("app/sabbaq/telemetry/TelemetryRepository.kt")
        val once = t.substringAfter("private fun crashEventOnce(").substringBefore("return toEvent(")
        assertFalse("putString(CRASH_MARKER" in once)
        assertTrue("crashMarkerToCommit = marker" in once)
        assertTrue("enqueue(listOf(it)); commitCrashMarker(app)" in t)
        assertTrue("synchronized(this) { runCatching {" in src("app/sabbaq/CrashLog.kt"))
    }

    /** F-08: a memo never keeps a value computed across its clear, the config has one writer, a shut pool is no failure. */
    @Test fun f08_memo_config_and_pool() {
        assertTrue("if (generation.get() == g) entry = Entry(key, it)" in src("app/sabbaq/service/maps/MapPackStore.kt"))
        val s = src("app/sabbaq/Settings.kt")
        assertTrue("val engineConfig: EngineConfig" in s)
        assertFalse("var engineConfig: EngineConfig" in s)
        val h = (src("app/sabbaq/service/engine/EngineHost.kt") + "\n" + src("app/sabbaq/service/engine/EngineHostRemote.kt"))
        assertTrue("try { readerPool.execute { hostDeliverRead(work()) } } catch (_: RejectedExecutionException) {}" in h)
    }

    /** F-09: a load that threw is tried again later; a load that answered null is the answer. */
    @Test fun f09_a_read_error_is_not_kept() {
        val once = app.sabbaq.service.zones.LoadOnce<String>()
        assertEquals(null, once.get { throw java.io.IOException("busy") })
        // Within the retry gap the error is not asked again.
        assertEquals(null, once.get { "too soon" })
        val none = app.sabbaq.service.zones.LoadOnce<String>()
        assertEquals(null, none.get { null })
        assertEquals("absent stays absent", null, none.get { "never" })
        assertTrue("RETRY_MS" in src("app/sabbaq/service/zones/CityIndexStore.kt"))
    }

    /** I-01: one drain of the outgoing traces waits at a time. */
    @Test fun i01_one_drain_per_burst() {
        assertTrue("if (drainScheduled.compareAndSet(false, true)) worker.launch { drainScheduled.set(false); drainOutgoing() }" in
            src("app/sabbaq/telemetry/TelemetryRepository.kt"))
    }

    /** I-06: an exception without a simple name still names its type. */
    @Test fun i06_anonymous_exception_is_named() {
        val anonymous = object : RuntimeException("x") {}
        assertTrue(app.sabbaq.ErrorWhere.of(anonymous).substringAfter("e=").isNotEmpty())
    }

    /** H-03: the notification's decision runs the zone stage, as the window's does. */
    @Test fun h03_the_notification_decision_meets_the_zone_stage() {
        val n = src("app/sabbaq/service/SabbaqNotificationService.kt")
        assertTrue("DecisionEngine.decide(ride, cfg, false, zones)" in n)
    }
}
