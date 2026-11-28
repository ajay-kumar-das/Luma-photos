package com.luma.photos.core

data class MediaId(val volume: String, val rowId: Long)
data class Revision(val storeVersion: String, val generation: Long?, val modifiedSeconds: Long, val bytes: Long)
data class MediaRef(val id: MediaId, val revision: Revision)
enum class MediaKind { IMAGE, VIDEO }
enum class Access { FULL, SELECTED, DENIED }
data class MediaSummary(val ref: MediaRef, val kind: MediaKind, val capturedMs: Long, val width: Int, val height: Int, val durationMs: Long)
data class Cursor(val capturedMs: Long, val id: MediaId, val catalogRevision: Long)
data class Page<T>(val items: List<T>, val next: Cursor?)
data class Filter(val kind: MediaKind? = null, val fromMs: Long? = null, val untilMs: Long? = null)
enum class Failure { DENIED, MISSING, STALE_CURSOR, CONFLICT, LOCKED, NO_SPACE, UNSUPPORTED, CORRUPT, RETRYABLE }
sealed interface Outcome<out T> {
 data class Ok<T>(val value: T): Outcome<T>
 data class Error(val reason: Failure): Outcome<Nothing>
}
interface MediaRepository {
 suspend fun access(): Access
 suspend fun page(filter: Filter, cursor: Cursor?, limit: Int): Outcome<Page<MediaSummary>>
 suspend fun reconcile(): Outcome<Unit>
}
data class OperationId(val value: String)
sealed interface OperationState {
 data object Pending: OperationState
 data class ConsentRequired(val operation: OperationId): OperationState
 data object Completed: OperationState
 data class Failed(val reason: Failure): OperationState
}
interface VaultRepository {
 suspend fun hide(operation: OperationId, ref: MediaRef): Outcome<OperationState>
 suspend fun restore(operation: OperationId, itemId: String): Outcome<OperationState>
 suspend fun status(operation: OperationId): Outcome<OperationState>
 fun lock()
}
enum class IndexStage { METADATA, COLOR_HASH, LABELS, OCR, FACES, COLLECTIONS }
data class IndexClaim(val ref: MediaRef, val stage: IndexStage, val modelVersion: Int, val token: String, val leaseUntilMs: Long)
interface IndexScheduler {
 suspend fun enqueue(ref: MediaRef): Outcome<Unit>
 suspend fun claim(stage: IndexStage, nowMs: Long): Outcome<IndexClaim?>
 suspend fun retry(claim: IndexClaim, retryAtMs: Long): Outcome<Unit>
}
