@OptIn(kotlin.js.ExperimentalJsExport::class)
@JsExport
fun benchRead(samplesJson: String, policyBodyJson: String, rounds: Int): String = benchCore(samplesJson, policyBodyJson, rounds)
