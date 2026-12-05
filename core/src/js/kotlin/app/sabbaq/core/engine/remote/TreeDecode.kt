package app.sabbaq.core.engine.remote

import app.sabbaq.core.Bounds

/**
 * The screen [EngineCode.encodeTree] wrote, read by the interpreter's own JSON reader (audit 10 UPG-06): the engine's
 * Kotlin reader compiled to JavaScript built a second tree of JSON elements first, about ten times slower. The same
 * nodes as EngineCode.decodeTree, field for field; null for text that is not a list of nodes (the slow reader then says why).
 */
internal object TreeDecode {
    fun fast(treeJson: String): List<EngineCode.WireNode>? {
        val arr: dynamic = try { js("JSON.parse")(treeJson) } catch (e: Throwable) { return null }
        if (!(js("Array.isArray")(arr) as Boolean)) return null
        val size = arr.length as Int
        val out = ArrayList<EngineCode.WireNode>(size)
        for (i in 0 until size) {
            val o: dynamic = arr[i]
            if (o == null || jsTypeOf(o) != "object") return null
            val p = int(o.p)
            val parent = p?.takeIf { it in out.indices }?.let { out[it] }
            val b: dynamic = o.b
            val rect = if (b != null && (js("Array.isArray")(b) as Boolean) && (b.length as Int) == 4)
                Bounds(int(b[0]) ?: 0, int(b[1]) ?: 0, int(b[2]) ?: 0, int(b[3]) ?: 0) else Bounds(0, 0, 0, 0)
            val node = EngineCode.WireNode(
                text = str(o.t), description = str(o.ds), className = str(o.c), viewId = str(o.v),
                isClickable = int(o.k) == 1, isEnabled = int(o.e) != 0, isCheckable = int(o.ck) == 1,
                isChecked = int(o.cd) == 1, isSelected = int(o.se) == 1, stateText = str(o.st),
                rect = rect, parentNode = parent, wireIndex = i,
            )
            parent?.kids?.add(node)
            out += node
        }
        return out
    }

    private fun str(v: dynamic): String? = if (jsTypeOf(v) == "string") v as String else null
    private fun int(v: dynamic): Int? = if (jsTypeOf(v) == "number") (v as Double).toInt() else null
}
