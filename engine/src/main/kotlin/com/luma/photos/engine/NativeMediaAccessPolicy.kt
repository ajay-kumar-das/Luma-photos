package com.luma.photos.engine

import android.os.CancellationSignal
import com.luma.photos.core.AccessScope
import com.luma.photos.core.MediaAccessPolicy
import com.luma.photos.core.MediaRef
import com.luma.photos.core.Outcome

/** Performs a live, cancellable check on the decoder worker immediately before opening media. */
interface NativeMediaAccessPolicy : MediaAccessPolicy {
    fun authorizeForDecode(
        ref: MediaRef,
        scope: AccessScope,
        signal: CancellationSignal,
    ): Outcome<Unit>
}
