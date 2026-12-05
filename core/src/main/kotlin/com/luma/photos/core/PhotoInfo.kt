package com.luma.photos.core

data class PhotoInfo(
    val name: String?,
    val mime: String?,
    val bytes: Long?,
    val width: Long?,
    val height: Long?,
    val capturedMs: Long?,
    val folder: String?,
    val camera: CameraInfo? = null,
) {
    val extension: String?
        get() {
            val filename = name ?: return null
            val dot = filename.lastIndexOf('.')
            return if (dot > 0) filename.substring(dot + 1).takeIf { it.isNotBlank() } else null
        }
}

fun relativePhotoFolder(value: String?): String? {
    if (value.isNullOrBlank() || value.startsWith('/')) return null
    return value.takeUnless { ".." in it.split('/') }
}

data class CameraInfo(
    val make: String?,
    val model: String?,
    val lens: String?,
    val focalMm: String?,
    val iso: String?,
    val aperture: String?,
    val shutterSeconds: String?,
)
