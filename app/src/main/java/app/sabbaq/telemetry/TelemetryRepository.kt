package app.sabbaq.telemetry

import app.sabbaq.fleet.KeepAlive
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import app.sabbaq.BuildConfig
import app.sabbaq.CrashLog
import app.sabbaq.core.OfferTelemetryContract
import app.sabbaq.core.OfferTelemetryEvent
import app.sabbaq.core.TelemetryAggregator
import app.sabbaq.core.TelemetryStage
import app.sabbaq.core.TelemetryUploadPolicy
import app.sabbaq.network.SupabaseClient
import app.sabbaq.service.ProfileRepository
import app.sabbaq.service.RideAppScanner
import app.sabbaq.core.RideAppDiscovery
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/**
 * Automatic producer bridge. It has no access to accessibility text or offer payloads.
 * [trace] is safe on the accessibility thread: it only touches the in-memory aggregator and
 * hands persistence to a single background worker that also owns every upload.
 */
object TelemetryRepository {
    private const val PREFS = "sabbaq_telemetry_identity"
    private const val INSTALLATION = "installation_id"
    private const val HEARTBEAT_INTERVAL_MS = 5 * 60_000L
    private const val DEVICE_INFO_INTERVAL_MS = 6 * 60 * 60_000L
    /** A burst of changes (the city's map, names and districts land within seconds) sends one region report. */
    private const val REGION_SETTLE_MS = 30_000L
    private const val MAX_BATCHES_PER_FLUSH = 10
    private const val TARGET_VERSION_TTL_MS = 10 * 60_000L
    private const val STARTUP_DELAY_MS = 20_000L
    private const val CRASH_MARKER = "reported_crash"
    private const val SERVICE_PROVIDER = "sabbaq"

    /** Ride-hailing package per bundled profile id, used only to read the installed version. */
    private val providerPackages = mapOf(
        "jeeny" to "me.com.easytaxista",
        "bolt" to "ee.mtakso.driver",
        "petra" to "com.PetraRide_Captain",
    )

    enum class UploadState { IDLE, UPLOADED, WAITING_FOR_SESSION, RETRYING, BATCH_DROPPED }

    data class Status(
        val correlationId: String?,
        val pending: Int,
        val lastUploadEpochMs: Long?,
        val state: UploadState,
        val funnel: List<TelemetryAggregator.FunnelRow>,
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val aggregator = TelemetryAggregator()
    @Volatile private var queue: TelemetryQueue? = null
    @Volatile private var correlation: String? = null
    @Volatile private var appContext: Context? = null
    @Volatile private var loop: Job? = null
    @Volatile private var pending = 0
    @Volatile private var lastUploadEpochMs: Long? = null
    @Volatile private var uploadState = UploadState.IDLE
    @Volatile var serviceConnected: Boolean = false
    @Volatile private var lastRegion: String? = null
    private val regionLock = Any()
    private var regionJob: Job? = null
    private val targetVersions = HashMap<String, Pair<String?, Long>>()

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        queue = TelemetryQueue.create(app)
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val installation = prefs.getString(INSTALLATION, null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString(INSTALLATION, it).apply()
        }
        correlation = OfferTelemetryContract.correlationId(installation)
        startLoop()
    }

    /** Records one observation; never blocks and never throws into the caller. */
    fun trace(
        stage: TelemetryStage,
        reasonCode: String? = null,
        detail: String? = null,
        provider: String = "sabbaq",
        score: Int? = null,
        latencyMs: Long? = null,
    ) {
        val id = correlation ?: return
        val emission = runCatching {
            aggregator.observe(stage, reasonCode?.lowercase(), provider, detail, SystemClock.elapsedRealtime())
        }.getOrNull() ?: return
        val observedAt = System.currentTimeMillis()
        worker.launch { enqueue(listOf(toEvent(id, emission, score, latencyMs, observedAt))) }
    }

    /** Support-safe identifier only; does not expose queued events or telemetry payloads. */
    fun currentCorrelationId(): String? = correlation

    fun status(): Status = Status(correlation, pending, lastUploadEpochMs, uploadState, aggregator.funnel())

    /**
     * Account deletion: nothing tied to the account may stay on the device. Drops the queue and
     * counters and rotates the installation id so later rows cannot be linked to the old ones.
     */
    fun clearForAccountDeletion() {
        val app = appContext ?: return
        aggregator.reset()
        val newInstallation = UUID.randomUUID().toString()
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(INSTALLATION, newInstallation).remove(CRASH_MARKER).apply()
        correlation = OfferTelemetryContract.correlationId(newInstallation)
        worker.launch { runCatching { queue?.clearAll(); pending = 0 } }
    }

    /** Drains counters and uploads now, e.g. when the service stops or the driver asks for it. */
    fun flushNow() {
        worker.launch { runCatching { drainCounters(); flush() } }
    }

    /**
     * The device heartbeat at once, not in up to 5 minutes: the administration's «monitoring now»
     * follows the driver's switch within seconds (2026-11-03: a driver showed stopped while working).
     */
    /** Which conditions are on (flags only, no value): sent every 6 hours and when the driver saves them. */
    fun conditionsNow() {
        runCatching { trace(TelemetryStage.DEVICE_INFO, "conditions", detail = app.sabbaq.core.engine.ConditionFlags.of(app.sabbaq.Settings.engineConfig)) }
    }

    /** Which ride apps this phone has (RideAppsReport), every 6 hours: the administration sees which app to focus on. */
    private fun rideAppsNow() {
        val ctx = appContext ?: return
        val scan = runCatching { RideAppScanner.scan(ctx, ProfileRepository.current()) }.getOrNull() ?: return
        val readable = scan.readable.map { it.provider }.toSet()
        val elsewhere = (scan.otherProfile + scan.unknownPackage).map { it.provider }.toSet()
        trace(TelemetryStage.DEVICE_INFO, "ride_apps", detail = app.sabbaq.core.RideAppsReport.detail(readable, elsewhere, ::installedVersion))
    }

    /**
     * The region report 30 s after its state changes, not only every 6 hours (owner 2026-11-11: the city's files
     * reaching the phone must show the same hour): the service connecting, a saved setting, the zone policy, or the
     * city's map, names or districts downloaded. Sent only when it differs from the last one.
     */
    fun regionSoon() {
        synchronized(regionLock) {
            regionJob?.cancel()
            regionJob = worker.launch {
                delay(REGION_SETTLE_MS)
                runCatching { regionNow(force = false) }
            }
        }
    }

    /** The city pack's id, the zone state and the city's files on the phone (RegionReport), so support sees where zones and places go wrong. */
    private fun regionNow(force: Boolean) {
        val ctx = appContext ?: return
        val city = runCatching { app.sabbaq.fleet.ZonePolicyRepository.city() }.getOrNull()
        val places = runCatching { app.sabbaq.service.zones.ZoneStore.poiIndex()?.size }.getOrNull()
        val effective = runCatching { app.sabbaq.fleet.FleetRepository.effectiveConfig(app.sabbaq.Settings.engineConfig) }.getOrNull() ?: return
        val files = runCatching {
            app.sabbaq.core.engine.zones.RegionReport.CityFiles(
                names = app.sabbaq.service.zones.CityIndexStore.namesInCity(ctx),
                districts = app.sabbaq.service.zones.CityIndexStore.districtCount(ctx),
                map = app.sabbaq.service.maps.MapPackStore.hasCityMap(ctx),
                ready = app.sabbaq.fleet.ZonePolicyRepository.readyInCity(city),
            )
        }.getOrNull()
        val detail = app.sabbaq.core.engine.zones.RegionReport.detail(
            city, app.sabbaq.service.zones.ZoneStore.fixAgeMs(), effective, places, networkCountry(ctx), files)
        if (!force && detail == lastRegion) return
        lastRegion = detail
        trace(TelemetryStage.DEVICE_INFO, "region", detail = detail)
    }

    /** The mobile network's (else the SIM's) two-letter country; no permission is needed. */
    internal fun networkCountry(context: Context): String? = runCatching {
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager
        tm?.networkCountryIso?.takeIf { it.isNotBlank() } ?: tm?.simCountryIso?.takeIf { it.isNotBlank() }
    }.getOrNull()

    fun heartbeatNow() {
        worker.launch { runCatching { heartbeat(); drainCounters(); flush() } }
    }

    /** What a manual send achieved, for the button that asked for it. */
    sealed interface SendResult {
        data class Sent(val events: Int) : SendResult
        data object NoSession : SendResult
        data object Retrying : SendResult
        data object Rejected : SendResult
    }

    /**
     * The driver's «إرسال التشخيص الآن»: adds a fresh heartbeat so support sees the phone's
     * current state, uploads everything queued and reports the actual outcome.
     */
    suspend fun sendNow(): SendResult = worker.async {
        runCatching {
            drainCounters()
            heartbeat()
            val before = pending
            flush()
            when {
                pending == 0 -> SendResult.Sent(before)
                uploadState == UploadState.WAITING_FOR_SESSION -> SendResult.NoSession
                uploadState == UploadState.BATCH_DROPPED -> SendResult.Rejected
                else -> SendResult.Retrying
            }
        }.getOrDefault(SendResult.Retrying)
    }.await()

    private fun startLoop() {
        if (loop?.isActive == true) return
        loop = worker.launch {
            // Lets App.onCreate finish SupabaseClient.init and session restore before the
            // first heartbeat reads license state.
            delay(STARTUP_DELAY_MS)
            var lastHeartbeat = 0L
            var lastDeviceInfo = 0L
            while (isActive) {
                runCatching {
                    val now = SystemClock.elapsedRealtime()
                    if (lastHeartbeat == 0L || now - lastHeartbeat >= HEARTBEAT_INTERVAL_MS) {
                        lastHeartbeat = now
                        heartbeat()
                    }
                    if (lastDeviceInfo == 0L || now - lastDeviceInfo >= DEVICE_INFO_INTERVAL_MS) {
                        lastDeviceInfo = now
                        appContext?.let { trace(TelemetryStage.DEVICE_INFO, "periodic", detail = KeepAlive.deviceInfo(it)) }
                        conditionsNow()
                        rideAppsNow()
                        regionNow(force = true)
                    }
                    drainCounters()
                    flush()
                }
                delay(TelemetryUploadPolicy.FLUSH_INTERVAL_MS)
            }
        }
    }

    private fun heartbeat() {
        val id = correlation ?: return
        val app = appContext ?: return
        val scan = runCatching { RideAppScanner.scan(app, ProfileRepository.current()) }.getOrNull()
        val health = DeviceHealthProbe.read(
            app,
            serviceConnected,
            targetInstalled = scan?.readable("jeeny") ?: (installedVersion("jeeny") != null),
            targetInOtherProfile = scan?.otherProfile?.any { it.provider == "jeeny" } == true,
            targetUnknownPackage = scan?.unknownPackage?.any { it.provider == "jeeny" } == true,
        )
        val now = System.currentTimeMillis()
        val event = toEvent(id, TelemetryAggregator.Emission(
            TelemetryAggregator.Key(TelemetryStage.HEARTBEAT, health.primaryIssue(), "jeeny"), 1, health.flags()),
            null, null, now)
        enqueue(listOfNotNull(event, crashEventOnce(id, app, now)) + discoveryEvents(id, scan, now))
    }

    private val reportedDiscoveries = HashSet<String>()

    /**
     * Each ride app found where Sabbaq cannot read it (another profile, an unlisted package) is
     * reported once per process with its package name, so the administration can add the package
     * to the profile over the air or guide the driver to the readable copy.
     */
    private fun discoveryEvents(id: String, scan: RideAppScanner.Scan?, now: Long): List<OfferTelemetryEvent> {
        scan ?: return emptyList()
        val found = scan.otherProfile.map { it to "found_other_profile" } + scan.unknownPackage.map { it to "found_unknown_package" }
        return found.mapNotNull { (candidate, reason) ->
            val detail = RideAppDiscovery.detailFor(candidate.packageName) ?: return@mapNotNull null
            if (!synchronized(reportedDiscoveries) { reportedDiscoveries.add("$reason:$detail") }) return@mapNotNull null
            toEvent(id, TelemetryAggregator.Emission(
                TelemetryAggregator.Key(TelemetryStage.PACKAGE_SEEN, reason, candidate.provider), 1, detail), null, null, now)
        }
    }

    /**
     * Reports the stored crash record once: exception type plus the first Sabbaq frame, which is
     * enough to locate the fault. Messages are never read (CrashLog does not keep them).
     */
    private fun crashEventOnce(id: String, app: Context, now: Long): OfferTelemetryEvent? {
        val text = CrashLog.read(app) ?: return null
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val marker = text.hashCode().toString()
        if (prefs.getString(CRASH_MARKER, null) == marker) return null
        prefs.edit().putString(CRASH_MARKER, marker).apply()
        val lines = text.lines()
        val type = lines.getOrNull(2)?.substringAfterLast('.')?.lowercase()?.filter { it.isLetterOrDigit() || it == '_' }
        val frame = CrashLog.firstOwnFrame(lines)
        val location = frame?.let {
            val method = it.substringBefore('(').split('.').takeLast(2).joinToString(".")
            val line = it.substringAfterLast(':', "").substringBefore(')')
            (if (line.isEmpty()) "at=$method" else "at=$method:$line").lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it in "._:=" }.take(96)
        }
        return toEvent(id, TelemetryAggregator.Emission(
            TelemetryAggregator.Key(TelemetryStage.APP_CRASH, type?.ifBlank { null } ?: "unknown", SERVICE_PROVIDER), 1, location),
            null, null, now)
    }

    private fun drainCounters() {
        val id = correlation ?: return
        val target = queue ?: return
        val now = System.currentTimeMillis()
        val rows = aggregator.drain(SystemClock.elapsedRealtime()).map { toEvent(id, it, null, null, now) }
        val dropped = target.takeDroppedCount()
        val all = if (dropped > 0) rows + toEvent(id, TelemetryAggregator.Emission(
            TelemetryAggregator.Key(TelemetryStage.QUEUE_DROPPED, "device_queue", "sabbaq"), dropped, null), null, null, now) else rows
        enqueue(all)
    }

    private suspend fun flush() {
        val target = queue ?: return
        repeat(MAX_BATCHES_PER_FLUSH) {
            val batch = target.peek() ?: return
            val ids = batch.events.mapTo(HashSet()) { it.eventId }
            when (SupabaseClient.uploadOfferTelemetry(batch.events)) {
                TelemetryUploadPolicy.Outcome.ACCEPTED -> {
                    target.acknowledge(ids)
                    lastUploadEpochMs = System.currentTimeMillis()
                    uploadState = UploadState.UPLOADED
                }
                TelemetryUploadPolicy.Outcome.NO_SESSION -> {
                    target.failed(); uploadState = UploadState.WAITING_FOR_SESSION
                    pending = target.size(); return
                }
                TelemetryUploadPolicy.Outcome.TRANSIENT_FAILURE -> {
                    target.failed(); uploadState = UploadState.RETRYING
                    pending = target.size(); return
                }
                TelemetryUploadPolicy.Outcome.INVALID_BATCH -> {
                    val dropped = target.rejected(ids)
                    uploadState = if (dropped) UploadState.BATCH_DROPPED else UploadState.RETRYING
                    aggregator.observe(TelemetryStage.UPLOAD_REJECTED, if (dropped) "batch_dropped" else "batch_invalid",
                        SERVICE_PROVIDER, null, SystemClock.elapsedRealtime())?.let { emission ->
                        correlation?.let { id -> enqueue(listOf(toEvent(id, emission, null, null, System.currentTimeMillis()))) }
                    }
                    pending = target.size(); return
                }
            }
            pending = target.size()
        }
    }

    private fun enqueue(events: List<OfferTelemetryEvent>) {
        val target = queue ?: return
        if (events.isNotEmpty()) target.enqueueAll(events)
        pending = target.size()
    }

    private fun toEvent(
        correlationId: String,
        emission: TelemetryAggregator.Emission,
        score: Int?,
        latencyMs: Long?,
        nowEpochMs: Long,
    ) = OfferTelemetryEvent(
        eventId = OfferTelemetryContract.newId(),
        occurredAtEpochMs = nowEpochMs,
        correlationId = correlationId,
        appId = "sabbaq",
        appVersion = BuildConfig.VERSION_NAME,
        androidApi = Build.VERSION.SDK_INT,
        provider = emission.key.provider,
        stage = emission.key.stage,
        reasonCode = emission.key.reason,
        decisionScore = score,
        latencyMs = latencyMs,
        latencyBucket = latencyMs?.let(::bucket),
        eventCount = emission.count,
        detail = emission.detail,
        // Which profile version produced the observation: a fix published from the admin panel
        // can be confirmed (or ruled out) per device from the telemetry alone.
        profileVersion = runCatching { ProfileRepository.versionOf(emission.key.provider) }.getOrNull()?.let { "v$it" },
        // Which engine policy (0031) the phone read with: the server's guard compares versions by it.
        configVersion = runCatching { app.sabbaq.fleet.EnginePolicyRepository.policy().tag }.getOrNull(),
        targetAppVersion = installedVersion(emission.key.provider),
    )

    /**
     * The ride app's installed version; cached so PackageManager is queried at most every few minutes. Also read by
     * the engine when the policy has screen profiles, which may be limited to versions (schema 5).
     */
    @Suppress("DEPRECATION")
    fun installedVersion(provider: String): String? {
        val candidates = listOfNotNull(providerPackages[provider]) +
            runCatching { ProfileRepository.packagesOf(provider) }.getOrDefault(emptyList())
        if (candidates.isEmpty()) return null
        val now = SystemClock.elapsedRealtime()
        synchronized(targetVersions) {
            targetVersions[provider]?.let { (version, at) -> if (now - at < TARGET_VERSION_TTL_MS) return version }
        }
        val version = runCatching {
            val manager = appContext?.packageManager ?: return null
            candidates.distinct().firstNotNullOfOrNull { packageName ->
                runCatching {
                    if (Build.VERSION.SDK_INT >= 33) manager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0)).versionName
                    else manager.getPackageInfo(packageName, 0).versionName
                }.getOrNull()
            }
        }.getOrNull()
        synchronized(targetVersions) { targetVersions[provider] = version to now }
        return version
    }

    private fun bucket(ms: Long): String = when {
        ms < 100 -> "lt_100ms"
        ms < 500 -> "100_499ms"
        ms < 2000 -> "500_1999ms"
        else -> "gte_2000ms"
    }
}
