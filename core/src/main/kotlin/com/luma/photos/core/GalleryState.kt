package com.luma.photos.core

data class GalleryState(
    val items: List<MediaSummary> = emptyList(),
    val next: Cursor? = null,
    val loading: Boolean = false,
    val initialized: Boolean = false,
    val failure: Failure? = null
) {
    val canLoad: Boolean get() = !loading && (!initialized || next != null)
    fun start(): GalleryState = copy(loading = true, failure = null)
    fun accept(page: Page<MediaSummary>): GalleryState = copy(
        items = (items + page.items).distinctBy { it.ref.id },
        next = page.next, loading = false, initialized = true, failure = null
    )
    fun fail(reason: Failure): GalleryState = copy(loading = false, failure = reason)
}
