package com.luma.photos

import android.database.SQLException
import com.luma.photos.core.AccessScope
import com.luma.photos.core.Failure
import com.luma.photos.core.Outcome
import com.luma.photos.data.CatalogView
import com.luma.photos.data.TimelineRepository
import com.luma.photos.feature.LibraryAccess
import com.luma.photos.feature.LibraryDateAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

internal class ForegroundDates(
    private val repository: TimelineRepository,
    private val publication: () -> ForegroundCatalogState.Publication?,
    private val authorized: (AccessScope) -> Boolean,
) : LibraryDateAccess {
    override suspend fun bounds(
        access: LibraryAccess.Available,
        zone: ZoneId,
    ) = read(access) { repository.dateBounds(it, zone) }

    override suspend fun resolve(
        access: LibraryAccess.Available,
        day: LocalDate,
        zone: ZoneId,
    ) = read(access) { repository.dateAnchor(it, day, zone) }

    private suspend fun <T : Any> read(
        access: LibraryAccess.Available,
        query: suspend (CatalogView) -> T?,
    ): Outcome<T> =
        withContext(Dispatchers.IO) {
            val current = publication()?.takeIf { it.access == access }
            if (current == null || !authorized(access.scope)) return@withContext Outcome.Error(Failure.STALE)
            try {
                val result = query(current.view)
                if (publication() !== current || !authorized(access.scope)) {
                    Outcome.Error(Failure.STALE)
                } else {
                    result?.let { Outcome.Ok(it) } ?: Outcome.Error(Failure.MISSING)
                }
            } catch (_: SQLException) {
                Outcome.Error(Failure.RETRYABLE)
            } catch (_: SecurityException) {
                Outcome.Error(Failure.DENIED)
            }
        }
}
