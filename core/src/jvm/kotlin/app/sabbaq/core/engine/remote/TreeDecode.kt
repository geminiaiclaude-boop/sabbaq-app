package app.sabbaq.core.engine.remote

/** On the phone the serializer reads the screen ([EngineCode.decodeTree]); only the package has a faster reader. */
internal object TreeDecode {
    fun fast(treeJson: String): List<EngineCode.WireNode>? = null
}
