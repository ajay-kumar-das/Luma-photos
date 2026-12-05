package com.luma.photos

import com.luma.photos.core.AccessKind
import com.luma.photos.core.AccessScope
import com.luma.photos.core.CatalogAccess
import com.luma.photos.core.MediaRef
import com.luma.photos.data.CatalogView
import com.luma.photos.data.MediaChange
import com.luma.photos.feature.LibraryAccess
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The foreground session serializes these transitions with its event fence. */
internal class ForegroundCatalogState {
    private val state = MutableStateFlow<LibraryAccess>(LibraryAccess.Indexing)
    val access = state.asStateFlow()
    private var epoch = 0L
    var publication: Publication? = null
        private set

    fun scope(): AccessScope = publication?.access?.scope ?: AccessScope(epoch, AccessKind.DENIED)

    fun hide(status: LibraryAccess = LibraryAccess.Indexing) {
        epoch++
        publication = null
        state.value = status
    }

    fun observeChange(
        change: MediaChange,
        grants: CatalogAccess,
    ) {
        if (change == MediaChange.STORAGE || grants.selected) hide()
        checkGrants(grants)
    }

    fun checkGrants(grants: CatalogAccess) {
        val previous = publication?.view?.access
        if (previous != null && previous != grants) hide()
    }

    fun checkAuthority(versions: Map<String, String>) {
        val previous = publication?.view?.versions
        if (previous != null && previous != versions) hide()
    }

    fun prepare(view: CatalogView): Publication? {
        if (publication?.view == view) return null
        if (publication != null) hide()
        val scope = AccessScope(++epoch, if (view.access.selected) AccessKind.SELECTED else AccessKind.FULL)
        return Publication(LibraryAccess.Available(scope, view.access), view)
    }

    fun publish(value: Publication) {
        publication = value
        state.value = value.access
    }

    data class Publication(val access: LibraryAccess.Available, val view: CatalogView)
}

internal fun CatalogAccess.permitsPreview(ref: MediaRef): Boolean {
    val kind = ref.incarnation?.kind ?: return false
    return forKind(kind) != AccessKind.DENIED
}

/** Fixed coalescing window and one retry when a scan went stale without a queued event. */
internal suspend fun refreshCatalog(
    changes: ReceiveChannel<Unit>,
    coalesce: suspend () -> Unit,
    reconcile: suspend () -> Boolean,
) {
    var mayRetry = true
    while (true) {
        val stale = reconcile()
        val queued = changes.tryReceive()
        when {
            queued.isClosed -> return
            queued.isSuccess -> mayRetry = true
            stale && mayRetry -> mayRetry = false
            else -> {
                if (changes.receiveCatching().isClosed) return
                mayRetry = true
            }
        }
        coalesce()
        if (changes.tryReceive().isSuccess) mayRetry = true
    }
}
