package com.luma.photos.feature

import android.graphics.Bitmap
import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.paging.PagingData
import com.luma.photos.core.AccessScope
import com.luma.photos.core.CatalogAccess
import com.luma.photos.core.DecodeAdmission
import com.luma.photos.core.Failure
import com.luma.photos.core.MediaId
import com.luma.photos.core.MediaKind
import com.luma.photos.core.MediaRef
import com.luma.photos.core.Outcome
import com.luma.photos.core.PhotoInfo
import com.luma.photos.core.ScrubDates
import com.luma.photos.core.ThumbnailRequest
import com.luma.photos.core.TimelineEntry
import com.luma.photos.core.TimelineLevel
import com.luma.photos.core.TimelinePosition
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.ZoneId

sealed interface LibraryAccess {
    data object Indexing : LibraryAccess

    data object Denied : LibraryAccess

    data class Available(
        val scope: AccessScope,
        val grants: CatalogAccess,
    ) : LibraryAccess

    data class Failed(
        val reason: Failure,
    ) : LibraryAccess
}

interface LibraryDateAccess {
    suspend fun bounds(
        access: LibraryAccess.Available,
        zone: ZoneId,
    ): Outcome<ScrubDates>

    suspend fun resolve(
        access: LibraryAccess.Available,
        day: LocalDate,
        zone: ZoneId,
    ): Outcome<TimelinePosition>
}

interface LibrarySession {
    val dates: LibraryDateAccess? get() = null

    suspend fun load(
        request: ThumbnailRequest,
        admission: DecodeAdmission,
    ): Outcome<Bitmap>

    val prefetchEnabled: StateFlow<Boolean>
    val access: StateFlow<LibraryAccess>

    fun photoInfo(
        ref: MediaRef,
        scope: AccessScope,
    ): Flow<Outcome<PhotoInfo>> = kotlinx.coroutines.flow.flowOf(Outcome.Error(Failure.UNSUPPORTED))

    fun viewingPhoto(active: Boolean) {}

    suspend fun whileVisible()

    fun refresh(hide: Boolean)

    fun timeline(
        access: LibraryAccess.Available,
        level: TimelineLevel,
        zone: ZoneId,
        anchor: () -> TimelinePosition?,
    ): Flow<PagingData<TimelineEntry>>
}

class LibraryViewModel(
    private val session: LibrarySession,
    private val savedState: SavedStateHandle,
) : ViewModel() {
    internal val dates = session.dates
    val access = session.access
    private val initialLevel = savedState.get<String>("level")?.let(TimelineLevel::valueOf) ?: TimelineLevel.ALL_PHOTOS
    private val mutableLevel = MutableStateFlow(initialLevel)
    val level: StateFlow<TimelineLevel> = mutableLevel
    val prefetchEnabled = session.prefetchEnabled

    @Volatile
    private var anchor = savedState.get<Bundle>("anchor")?.toPosition()
    private var offset = savedState.get<Float>("offset") ?: 0f

    fun setLevel(value: TimelineLevel) {
        savedState["level"] = value.name
        mutableLevel.value = value
    }

    fun rememberViewport(
        entry: TimelineEntry,
        fraction: Float,
    ) {
        val previous = anchor
        val range = entry.range
        val resolved = entry.anchorResolution?.takeIf { it.requested == previous }?.resolved
        val preserved = previous?.takeIf { range != null && it.capturedMs in range.startMs until range.endExclusiveMs }
        val position = resolved ?: preserved ?: entry.media.position
        if (position != previous) {
            anchor = position
            savedState["anchor"] = position.toBundle()
        }
        offset = fraction.coerceIn(0f, 1f)
        savedState["offset"] = offset
    }

    internal fun jumpTo(
        position: TimelinePosition?,
        fraction: Float,
    ) {
        anchor = position
        savedState["anchor"] = position?.toBundle()
        offset = fraction
        savedState["offset"] = fraction
    }

    internal val viewportPosition: TimelinePosition? get() = anchor

    val viewportFraction: Float get() = offset

    internal var photoStop: Int
        get() = savedState.get<Int>("photoStop")?.coerceIn(LAST_STOP - 1, LAST_STOP) ?: LAST_STOP
        set(value) {
            savedState["photoStop"] = value
        }

    internal var browser: TimelineNavigation? = null

    fun timeline(
        state: LibraryAccess.Available,
        level: TimelineLevel,
        zone: ZoneId,
    ) = session.timeline(state, level, zone) { anchor }

    private val selected = MutableStateFlow<MediaRef?>(null)
    internal val photo: StateFlow<MediaRef?> = selected

    internal fun selectPhoto(ref: MediaRef?) {
        session.viewingPhoto(ref != null)
        selected.value = ref
    }

    internal val photoInfo = session::photoInfo

    internal val previews = LibraryPreviews(session)

    // Two Activity instances can share this ViewModel during recreation. Finish teardown before reopening.
    private val foreground = Mutex()

    suspend fun whileVisible() = foreground.withLock { session.whileVisible() }

    fun retry() = session.refresh(hide = false)

    fun permissionChanged() = session.refresh(hide = true)

    private fun Bundle.toPosition(): TimelinePosition? {
        val volume = getString("volume")
        val epoch = getString("epoch")
        if (volume == null || epoch == null) return null
        val kind = getString("kind")?.let(MediaKind::valueOf)
        return TimelinePosition(MediaId(volume, getLong("row")), getLong("date"), epoch, getLong("incarnation"), kind)
    }

    private fun TimelinePosition.toBundle() =
        Bundle().apply {
            putString("volume", id.volume)
            putLong("row", id.rowId)
            putLong("date", capturedMs)
            putString("epoch", providerEpoch)
            putLong("incarnation", incarnation)
            putString("kind", kind?.name)
        }
}
