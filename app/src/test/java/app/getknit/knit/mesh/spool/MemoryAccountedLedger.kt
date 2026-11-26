package app.getknit.knit.mesh.spool

/** A [SpoolAccountedLedger] that outlives the [ScopeSync] it was handed to, as the database does a process. */
internal class MemoryAccountedLedger : SpoolAccountedLedger {
    // spool key → scope → blob ids, in the order they were put.
    private val rows = mutableMapOf<String, MutableMap<String, LinkedHashMap<String, Long>>>()

    fun ids(scopeHex: String): Set<String> = synchronized(rows) { rows.values.flatMap { it[scopeHex]?.keys.orEmpty() }.toSet() }

    override suspend fun load(now: Long): Map<String, Map<String, List<String>>> =
        synchronized(rows) {
            rows.mapValues { (_, scopes) -> scopes.mapValues { (_, ids) -> ids.filterValues { it > now }.keys.toList() } }
        }

    override suspend fun apply(
        spoolKey: String,
        ops: List<SpoolAccountedLedger.Op>,
    ) {
        synchronized(rows) {
            val scopes = rows.getOrPut(spoolKey) { mutableMapOf() }
            for (op in ops) {
                when (op) {
                    is SpoolAccountedLedger.Op.Put -> scopes.getOrPut(op.scopeHex) { linkedMapOf() }[op.blobIdHex] = op.expiresAt
                    is SpoolAccountedLedger.Op.Delete -> scopes[op.scopeHex]?.remove(op.blobIdHex)
                    is SpoolAccountedLedger.Op.ForgetScopes -> scopes.keys.removeAll(op.scopes)
                }
            }
        }
    }

    override suspend fun expire(now: Long) {
        synchronized(rows) { rows.values.forEach { scopes -> scopes.values.forEach { ids -> ids.values.removeAll { it <= now } } } }
    }
}
