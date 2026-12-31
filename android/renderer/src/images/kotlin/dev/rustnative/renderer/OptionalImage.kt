package dev.rustnative.renderer

import android.graphics.drawable.Drawable
import android.widget.ImageView
import coil3.asDrawable
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.size.Scale
import java.net.URI
import java.net.URISyntaxException

private val assetSegment = Regex("""[a-zA-Z0-9_\-]+(?:\.[a-zA-Z0-9_\-]+)*""")

internal fun loadOptionalImage(
    view: ImageView,
    source: String,
    sizePx: Int,
    onDrawable: (Drawable) -> Unit,
): (() -> Unit)? {
    val model =
        when {
            source.startsWith("asset://") -> assetModel(source.removePrefix("asset://"))
            BuildConfig.ALLOW_NETWORK_IMAGES && source.startsWith("https://") -> httpsModel(source)
            else -> null
        } ?: return null

    val context = view.context
    val request =
        ImageRequest.Builder(context)
            .data(model)
            .size(sizePx)
            .scale(Scale.FIT)
            .diskCachePolicy(CachePolicy.DISABLED)
            .target(onSuccess = { onDrawable(it.asDrawable(view.resources)) })
            .build()
    val disposable = context.imageLoader.enqueue(request)
    return disposable::dispose
}

private fun assetModel(path: String): String? =
    if (path.length <= 240 && path.split('/').all { assetSegment.matches(it) }) {
        "file:///android_asset/$path"
    } else {
        null
    }

private fun httpsModel(source: String): String? {
    val uri =
        try {
            URI(source)
        } catch (_: URISyntaxException) {
            return null
        }
    if (
        uri.scheme != "https" ||
            uri.host.isNullOrEmpty() ||
            uri.rawUserInfo != null ||
            uri.rawFragment != null
    ) {
        return null
    }
    return uri.toASCIIString()
}
