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
)

data class CameraInfo(
    val make: String?,
    val model: String?,
    val lens: String?,
    val focalMm: String?,
    val iso: String?,
    val aperture: String?,
    val shutterSeconds: String?,
)
