package app.songyan.ime.keyboard.engine

/**
 * Stands in for an engine that cannot open yet: the keyboard types English straight into the editor
 * and never composes, so nothing is lost when the real engine takes over.
 */
class DirectInputBackend : EngineBackend {
    override val kind = EngineBackendKind.RIME
    override val inputUnavailableReason: String? = null
    override val directInputOnly = true
    override val availableSchemas: List<KeyboardSchemaDescriptor> = emptyList()
    override val statusSummary = "direct input"
    override var spellingDemand: (() -> Boolean)? = null

    override suspend fun setup(
        sharedDirectory: String,
        userDirectory: String,
    ) = Unit

    override suspend fun selectSchema(schemaID: String) = Unit

    override suspend fun processKey(keyValue: String) = EngineSnapshot()

    override suspend fun selectCandidate(index: Int) = EngineSnapshot()

    override suspend fun nextPage() = EngineSnapshot()

    override suspend fun previousPage() = EngineSnapshot()

    override fun currentSnapshot() = EngineSnapshot()

    override suspend fun shutdown() = Unit
}
