package app.pita.ui

import coil3.request.ImageRequest

/** Bitmap hardware Android tidak bisa disalin ke gambar ekspor, jadi dimatikan khusus untuk ekspor. */
expect fun ImageRequest.Builder.forExport(): ImageRequest.Builder
