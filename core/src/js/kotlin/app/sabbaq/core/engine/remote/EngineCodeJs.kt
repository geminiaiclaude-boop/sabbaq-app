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
