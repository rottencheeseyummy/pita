package app.pita.ui

import coil3.request.ImageRequest
import coil3.request.allowHardware

actual fun ImageRequest.Builder.forExport(): ImageRequest.Builder = allowHardware(false)
