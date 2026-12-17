package com.piizx.coolcam.gallery

import android.net.Uri

data class MediaItem(
    val uri: Uri,
    val name: String,
    val isVideo: Boolean,
    val motionUri: Uri? = null
)
