package dev.rustnative.renderer

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources

internal fun nativeIcon(context: Context, name: String): Drawable? =
    nativeIcon(context, name, false)

internal fun nativeIcon(context: Context, name: String, selected: Boolean): Drawable? {
    val resource =
        when (name) {
            "home" -> if (selected) R.drawable.rn_icon_home_selected else R.drawable.rn_icon_home
            "components" ->
                if (selected) R.drawable.rn_icon_components_selected
                else R.drawable.rn_icon_components
            "speed" -> if (selected) R.drawable.rn_icon_speed_selected else R.drawable.rn_icon_speed
            "settings" ->
                if (selected) R.drawable.rn_icon_settings_selected else R.drawable.rn_icon_settings
            "info" -> R.drawable.rn_icon_info
            "plus" -> R.drawable.rn_icon_plus
            "minus" -> R.drawable.rn_icon_minus
            "reset" -> R.drawable.rn_icon_reset
            "chevron" -> R.drawable.rn_icon_chevron
            "back" -> R.drawable.rn_icon_back
            "close" -> R.drawable.rn_icon_close
            "search" -> R.drawable.rn_icon_search
            "check" -> R.drawable.rn_icon_check
            "arrow" -> R.drawable.rn_icon_arrow
            "spark" -> R.drawable.rn_icon_spark
            "play" -> R.drawable.rn_icon_play
            "palette" -> R.drawable.rn_icon_palette
            "list" -> R.drawable.rn_icon_list
            "layers" -> R.drawable.rn_icon_layers
            "code" -> R.drawable.rn_icon_code
            "heart" -> if (selected) R.drawable.rn_icon_heart_selected else R.drawable.rn_icon_heart
            "moon" -> R.drawable.rn_icon_moon
            "sun" -> R.drawable.rn_icon_sun
            "circle" ->
                if (selected) R.drawable.rn_icon_circle_selected else R.drawable.rn_icon_circle
            else -> return null
        }
    return AppCompatResources.getDrawable(context, resource)?.mutate()
}

internal fun contentWidget(
    context: AppCompatActivity,
    kind: Kind,
    id: Int,
    palette: ViewPalette,
    emit: (Event) -> Unit,
): Widget =
    when (kind) {
        Kind.RichText -> richText(context, palette)
        Kind.Image -> imageWidget(context, palette)
        Kind.Icon -> iconWidget(context, palette)
        Kind.Avatar -> avatar(context, palette)
        Kind.Badge -> badge(context, palette)
        Kind.IconButton -> iconButton(context, palette) { emit(Event.Tap(id)) }
        else -> error("Unsupported native content kind")
    }

private val emphasis = Regex("""(?<![\\*])(\*{1,2})(?!\*)([^*\r\n]+)\1(?!\*)""")

private fun richText(context: Context, palette: ViewPalette): Widget {
    val view = TextView(context)
    var previous: String? = null
    return Widget(
        view,
        render = { state ->
            if (state.text != previous) {
                view.text = styledText(state.text)
                previous = state.text
            }
            view.contentDescription = state.label.ifBlank { null }
            palette.applyText(
                view,
                state.typographyOr(Typography.Body),
                state.foregroundOr(Color.Text),
            )
        },
    )
}

private fun styledText(text: String): CharSequence {
    val result = SpannableStringBuilder()
    var position = 0
    for (match in emphasis.findAll(text)) {
        val span = match.groupValues[2]
        if (span.first().isWhitespace() || span.last().isWhitespace()) continue
        result.append(text, position, match.range.first)
        val start = result.length
        result.append(span)
        val face = if (match.groupValues[1].length == 2) Typeface.BOLD else Typeface.ITALIC
        result.setSpan(StyleSpan(face), start, result.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        position = match.range.last + 1
    }
    return if (position == 0) text else result.append(text, position, text.length)
}

private fun imageWidget(context: Context, palette: ViewPalette): Widget {
    val view =
        ImageView(context).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
    val binding = ImageBinding(view, 1024)
    return Widget(
        view,
        render = { state ->
            val isIcon = state.source.startsWith(ICON_SOURCE)
            view.imageTintList =
                if (isIcon) ColorStateList.valueOf(palette.get(state.foregroundOr(Color.Text)))
                else null
            view.describeForAccessibility(state.label, state.clickable)
            binding.render(state.source, state.showing)
        },
        close = binding::close,
    )
}

private fun avatar(context: Context, palette: ViewPalette): Widget {
    val background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    val view =
        FrameLayout(context).apply {
            minimumWidth = palette.dp(40)
            minimumHeight = palette.dp(40)
            this.background = background
            clipToOutline = true
        }
    val initials =
        TextView(context).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    val image =
        ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    view.addView(initials, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    view.addView(image, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    val binding =
        ImageBinding(image, 256) { showingImage ->
            initials.visibility = if (showingImage) View.INVISIBLE else View.VISIBLE
        }
    return Widget(
        view,
        render = { state ->
            background.setColor(palette.get(Color.Raised))
            if (!state.text.contentEquals(initials.text)) initials.text = state.text
            palette.applyText(
                initials,
                state.typographyOr(Typography.Label),
                state.foregroundOr(Color.Text),
            )
            val isIcon = state.source.startsWith(ICON_SOURCE)
            image.scaleType =
                if (isIcon) ImageView.ScaleType.CENTER_INSIDE else ImageView.ScaleType.CENTER_CROP
            image.imageTintList =
                if (isIcon) ColorStateList.valueOf(palette.get(state.foregroundOr(Color.Text)))
                else null
            view.describeForAccessibility(state.label.ifBlank { state.text }, state.clickable)
            binding.render(state.source, state.showing)
        },
        close = binding::close,
    )
}

private fun badge(context: Context, palette: ViewPalette): Widget {
    val background = GradientDrawable().apply { cornerRadius = palette.dp(100).toFloat() }
    val view =
        TextView(context).apply {
            this.background = background
            gravity = Gravity.CENTER
            setPaddingRelative(palette.dp(8), palette.dp(4), palette.dp(8), palette.dp(4))
        }
    return Widget(
        view,
        render = { state ->
            background.setColor(palette.get(Color.Raised))
            if (!state.text.contentEquals(view.text)) view.text = state.text
            view.contentDescription = state.label.ifBlank { null }
            palette.applyText(
                view,
                state.typographyOr(Typography.Label),
                state.foregroundOr(Color.Text),
            )
        },
    )
}

private fun iconWidget(context: Context, palette: ViewPalette): Widget {
    val view = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_INSIDE }
    val image = IconBinding(view, palette)
    return Widget(
        view,
        render = { state ->
            image.render(state)
            view.describeForAccessibility(state.label, state.clickable)
        },
    )
}

private fun iconButton(context: Context, palette: ViewPalette, onTap: () -> Unit): Widget {
    val view =
        ImageButton(context).apply {
            background = null
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            isFocusable = true
            setOnClickListener { onTap() }
        }
    val image = IconBinding(view, palette)
    var previousRipple: Int? = null
    return Widget(
        view,
        render = { state ->
            val minimum = palette.dp(palette.theme.controlHeight)
            view.minimumWidth = minimum
            view.minimumHeight = minimum
            view.isEnabled = state.enabled && !state.loading
            view.isSelected = state.checked
            view.contentDescription = state.label.ifBlank { state.hint }.ifBlank { null }
            val ripple = palette.get(Color.Accent)
            if (ripple != previousRipple) {
                view.foreground =
                    RippleDrawable(
                        ColorStateList.valueOf((ripple and 0x00ff_ffff) or 0x3300_0000),
                        null,
                        GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(android.graphics.Color.WHITE)
                        },
                    )
                previousRipple = ripple
            }
            image.render(state)
        },
        close = { view.setOnClickListener(null) },
    )
}

private class IconBinding(private val view: ImageView, private val palette: ViewPalette) {
    private var name = ""
    private var selected = false
    private var size = 0

    fun render(state: WidgetState) {
        val nextSize = palette.dp(palette.theme.iconSize)
        if (name != state.icon || selected != state.checked || size != nextSize) {
            val icon = nativeIcon(view.context, state.icon, state.checked)
            view.setImageDrawable(
                icon?.let {
                    object : InsetDrawable(it, 0) {
                        override fun getIntrinsicWidth(): Int = nextSize

                        override fun getIntrinsicHeight(): Int = nextSize
                    }
                }
            )
            name = state.icon
            selected = state.checked
            size = nextSize
        }
        val fallback =
            when {
                !state.enabled || state.loading -> Color.Muted
                state.checked -> Color.Accent
                else -> Color.Text
            }
        view.imageTintList = ColorStateList.valueOf(palette.get(state.foregroundOr(fallback)))
    }
}

private fun WidgetState.typographyOr(fallback: Typography): Typography =
    if (style.typography == Typography.Inherit) fallback else style.typography

private fun WidgetState.foregroundOr(fallback: Color): Color =
    if (style.foreground == Color.Inherit) fallback else style.foreground

private fun View.describeForAccessibility(label: String, clickable: Boolean) {
    contentDescription = label.ifBlank { null }
    importantForAccessibility =
        if (label.isBlank() && !clickable) View.IMPORTANT_FOR_ACCESSIBILITY_NO
        else View.IMPORTANT_FOR_ACCESSIBILITY_YES
}

private const val ICON_SOURCE = "icon:"

/** Stops optional image work when hidden or detached and ignores obsolete asynchronous results. */
private class ImageBinding(
    private val view: ImageView,
    private val sizePx: Int,
    private val onDrawable: (Boolean) -> Unit = {},
) : View.OnAttachStateChangeListener {
    private var source = ""
    private var showing = false
    private var generation = 0L
    private var cancel: (() -> Unit)? = null

    init {
        view.addOnAttachStateChangeListener(this)
    }

    fun render(source: String, showing: Boolean) {
        if (source == this.source && showing == this.showing) return
        this.source = source
        this.showing = showing
        update()
    }

    override fun onViewAttachedToWindow(view: View) {
        if (!source.startsWith(ICON_SOURCE)) update()
    }

    override fun onViewDetachedFromWindow(view: View) {
        if (cancel != null) clear()
    }

    fun close() {
        view.removeOnAttachStateChangeListener(this)
        clear()
    }

    private fun update() {
        clear()
        if (!showing) return
        if (source.startsWith(ICON_SOURCE)) {
            setDrawable(nativeIcon(view.context, source.removePrefix(ICON_SOURCE)))
        } else if (source.isNotBlank() && view.isAttachedToWindow) {
            val request = generation
            cancel =
                loadOptionalImage(view, source, sizePx) { drawable ->
                    if (generation == request) setDrawable(drawable)
                }
        }
    }

    private fun clear() {
        generation++
        cancel?.invoke()
        cancel = null
        setDrawable(null)
    }

    private fun setDrawable(drawable: Drawable?) {
        view.setImageDrawable(drawable)
        onDrawable(drawable != null)
    }
}
