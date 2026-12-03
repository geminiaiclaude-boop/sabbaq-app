@file:OptIn(kotlin.js.ExperimentalJsExport::class)

package app.sabbaq.core.engine.remote

/** What the app calls in the remote engine (globalThis.sabbaq_engine.app.sabbaq.core.engine.remote.*): EngineCode's own. */
@JsExport
fun engineApi(): Int = EngineCode.API

/** The newest policy schema this package's engine reads; the phone lowers a newer policy's phone-only keys for it. */
@JsExport
fun engineSchema(): Int = app.sabbaq.core.engine.EnginePolicy.SCHEMA

@JsExport
fun engineConfigure(configJson: String, policyJson: String): String = EngineCode.configure(configJson, policyJson)

@JsExport
fun engineHookPoints(): String = EngineCode.hookPoints()

/**
 * What this package speaks, for the phone that loads it (audit 10 UPG-10): its bridge, the newest policy schema it reads,
 * its host protocol and features. [hostJson] is what the phone speaks; an older phone does not ask.
 */
@JsExport
fun engineHandshake(hostJson: String): String = EngineCode.handshake(hostJson)

/** A fresh accept cycle, for the session replay that compares the package with the JVM (audit 10 UPG-15). */
@JsExport
fun engineHostReset(): String = EngineCode.resetHost()

/** The phone's load check on the made-up offers, run where the package is signed (scripts/engine_js/publish_engine.py). */
@JsExport
fun engineSelfTest(): String = EngineCode.selfTest()

@JsExport
fun engineHook(point: String, inputJson: String): String = EngineCode.hook(point, inputJson)

@JsExport
fun engineVerify(app: String, appVersion: String?, treeJson: String): String = EngineCode.verify(app, appVersion, treeJson)

@JsExport
fun engineRead(app: String, appVersion: String?, screenHeight: Int, treeJson: String, minutesSettled: Boolean, collectAddresses: Boolean,
               elapsedMs: Double, priceHolds: Int, rereads: Int, waiting: Boolean): String =
    EngineCode.read(app, appVersion, screenHeight, treeJson, minutesSettled, collectAddresses, elapsedMs.toLong(), priceHolds, rereads, waiting)

/**
 * The deterministic first draft of a screen profile from the broken version's samples (Gemini 279 #45, audit 11 UPG-13):
 * [app.sabbaq.core.engine.ProfileDraft] on the samples' trees, with no model; "" when the samples share no accept control.
 * The server's writer tries it, through [engineProfileGate], before it asks a model.
 */
@JsExport
fun engineProfileDraft(rideApp: String, version: String, samplesJson: String): String = runCatching {
    val rows = kotlinx.serialization.json.Json.parseToJsonElement(samplesJson) as kotlinx.serialization.json.JsonArray
    val trees = rows.mapNotNull { r ->
        ((r as? kotlinx.serialization.json.JsonObject)?.get("nodes") as? kotlinx.serialization.json.JsonArray)
            ?.let { app.sabbaq.core.engine.SampleReplay.tree(app.sabbaq.core.engine.SampleReplay.nodesOf(it)) }
    }
    app.sabbaq.core.engine.ProfileDraft.draft(rideApp, version, trees, emptyList())?.toString().orEmpty()
}.getOrElse { "" }

/**
 * The publishing gate for a screen profile (audit 11 UPG-02): samples, the profile and the active policy's body, as JSON;
 * the answer is [app.sabbaq.core.engine.ProfileGate.summary]. The server's writer runs it from this package, so the
 * replay is the phones' own reader, never a second copy.
 */
@JsExport
fun engineProfileGate(samplesJson: String, profileJson: String, activeJson: String?, negativesJson: String?): String = runCatching {
    val json = kotlinx.serialization.json.Json
    val active = activeJson?.takeIf { it.isNotBlank() }?.let { json.parseToJsonElement(it) as? kotlinx.serialization.json.JsonObject }
    val negatives = negativesJson?.takeIf { it.isNotBlank() }?.let { json.parseToJsonElement(it) as? kotlinx.serialization.json.JsonArray }
        ?: kotlinx.serialization.json.JsonArray(emptyList())
    app.sabbaq.core.engine.ProfileGate.summary(app.sabbaq.core.engine.ProfileGate.check(
        json.parseToJsonElement(samplesJson) as kotlinx.serialization.json.JsonArray,
        json.parseToJsonElement(profileJson) as kotlinx.serialization.json.JsonObject, active, negatives)).toString()
}.getOrElse { "{\"passes\":false,\"error\":\"bad_input\"}" }
