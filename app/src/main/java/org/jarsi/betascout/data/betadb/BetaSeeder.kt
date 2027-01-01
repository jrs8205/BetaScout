package org.jarsi.betascout.data.betadb

import org.jarsi.betascout.data.db.BetaProgramDao
import org.jarsi.betascout.data.db.toEntity
import org.jarsi.betascout.domain.BetaSource

class BetaSeeder(
    private val readCatalog: suspend () -> CatalogSnapshot?,
    /** Told which catalog reached the database, so its matching file can be published. */
    private val markApplied: suspend (CatalogSnapshot) -> Unit,
    private val dao: BetaProgramDao,
) {
    /** Only remote mirrors reach this writer. CatalogProvider owns bundle replacement. */
    suspend fun seed() {
        val snapshot = readCatalog() ?: return
        require(snapshot.source == BetaSource.REMOTE)
        if (snapshot.programs.isEmpty()) return
        dao.replaceAll(snapshot.programs.map { it.toEntity() })
        markApplied(snapshot)
    }
}
