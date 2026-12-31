package dev.rustnative.renderer

import android.graphics.drawable.Drawable
import android.widget.ImageView

internal fun loadOptionalImage(
    view: ImageView,
    source: String,
    sizePx: Int,
    onDrawable: (Drawable) -> Unit,
): (() -> Unit)? = null
