package dev.rustnative.renderer

import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.R as MaterialR
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.ShapeAppearanceModel
import com.google.android.material.snackbar.BaseTransientBottomBar
import com.google.android.material.snackbar.Snackbar

internal fun feedbackWidget(
    context: AppCompatActivity,
    kind: Kind,
    id: Int,
    palette: ViewPalette,
    emit: (Event) -> Unit,
): Widget =
    when (kind) {
        Kind.Dialog,
        Kind.BottomSheet -> modalWidget(context, kind, id, palette, emit)
        Kind.Snackbar -> snackbarWidget(context, id, palette, emit)
        Kind.Tooltip -> tooltipWidget(context, id, emit)
        Kind.ProgressIndicator -> progressWidget(context, palette)
        Kind.SkeletonLoader ->
            SkeletonView(context, palette).let {
                Widget(it, render = it::render, close = it::stop)
            }
        Kind.EmptyState,
        Kind.ErrorState -> messageWidget(context, kind, palette)
        else -> error("Unsupported feedback widget: $kind")
    }

/** Keeps one presentation per visible interval, even while Rust processes a dismissal. */
private abstract class FeedbackAnchor(private val activity: AppCompatActivity) : View(activity) {
    private var state: WidgetState? = null
    private var consumed = false
    private val showWhenAttached = Runnable { state?.let(::render) }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun render(next: WidgetState) {
        state = next
        if (!next.showing) consumed = false
        if (
            next.showing &&
                isAttachedToWindow &&
                !consumed &&
                !activity.isFinishing &&
                !activity.isDestroyed
        ) {
            present(next)
        } else {
            hide()
        }
    }

    protected fun consume(): Boolean {
        val current = state ?: return false
        if (consumed || !current.showing || !isAttachedToWindow) return false
        consumed = true
        return current.enabled && !current.loading
    }

    protected abstract fun present(state: WidgetState)

    protected abstract fun hide()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post(showWhenAttached)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(showWhenAttached)
        hide()
        super.onDetachedFromWindow()
    }

    fun close() {
        removeCallbacks(showWhenAttached)
        state = null
        hide()
    }
}

private fun modalWidget(
    context: AppCompatActivity,
    kind: Kind,
    id: Int,
    palette: ViewPalette,
    emit: (Event) -> Unit,
): Widget {
    val sheet = kind == Kind.BottomSheet
    val title = TextView(context).also { ViewCompat.setAccessibilityHeading(it, true) }
    val detail = TextView(context)
    val content = verticalFeedbackLayout(context)
    val cancel = MaterialButton(context)
    val confirm = MaterialButton(context)
    val actions =
        verticalFeedbackLayout(context).apply {
            addView(cancel, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(confirm, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    val panel =
        verticalFeedbackLayout(context).apply {
            addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(detail, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(content, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    val scroll = NestedScrollView(context).apply { addView(panel, MATCH_PARENT, WRAP_CONTENT) }
    val surface = MaterialShapeDrawable()

    val anchor =
        object : FeedbackAnchor(context) {
            private var dialog: Dialog? = null
            private var defaultAnimations = 0

            override fun present(state: WidgetState) {
                val foreground = state.style.foreground.or(Color.Text)
                palette.applyText(title, state.style.typography.or(Typography.Title), foreground)
                palette.applyText(detail, Typography.Body, Color.Muted)
                title.showText(state.text)
                detail.showText(state.hint)
                ViewCompat.setAccessibilityPaneTitle(
                    panel,
                    state.label.ifEmpty { state.text }.ifEmpty { null },
                )
                val inset = palette.dp(24 + state.style.padding)
                panel.setPaddingRelative(inset, inset, inset, inset)
                detail.setPaddingRelative(0, if (state.text.isEmpty()) 0 else palette.dp(8), 0, 0)

                val enabled = state.enabled && !state.loading
                val confirmLabel = state.options.getOrElse(0) { "" }
                val cancelLabel = state.options.getOrElse(1) { "" }
                actions.visibility =
                    if (confirmLabel.isEmpty() && cancelLabel.isEmpty()) View.GONE else View.VISIBLE
                actions.setPaddingRelative(0, palette.dp(16), 0, 0)
                confirm.showText(confirmLabel)
                cancel.showText(cancelLabel)
                styleAction(confirm, palette, enabled, primary = true)
                styleAction(cancel, palette, enabled, primary = false)

                val corner = palette.dp(state.style.radius.takeIf { it > 0 } ?: 28).toFloat()
                surface.shapeAppearanceModel =
                    ShapeAppearanceModel.builder()
                        .setTopLeftCornerSize(corner)
                        .setTopRightCornerSize(corner)
                        .setBottomLeftCornerSize(if (sheet) 0f else corner)
                        .setBottomRightCornerSize(if (sheet) 0f else corner)
                        .build()
                surface.fillColor =
                    ColorStateList.valueOf(palette.get(state.style.background.or(Color.Surface)))
                val outline = maxOf(state.style.border, if (palette.theme.highContrast) 2 else 0)
                surface.setStroke(palette.dp(outline).toFloat(), palette.get(Color.Outline))

                val active = dialog ?: createDialog()
                active.setCanceledOnTouchOutside(enabled)
                active.setCancelable(enabled)
                val animate = feedbackMotion(palette)
                active.window?.setWindowAnimations(if (animate) defaultAnimations else 0)
                if (active is BottomSheetDialog) active.behavior.isDraggable = enabled
                if (!active.isShowing) active.show()
            }

            private fun createDialog(): Dialog {
                val active =
                    if (sheet) {
                        BottomSheetDialog(context, R.style.feedback_sheet_theme).apply {
                            setContentView(scroll)
                            findViewById<View>(MaterialR.id.design_bottom_sheet)?.background =
                                surface
                            behavior.maxWidth = palette.dp(640)
                            behavior.skipCollapsed = true
                            behavior.state = BottomSheetBehavior.STATE_EXPANDED
                        }
                    } else {
                        MaterialAlertDialogBuilder(context)
                            .setBackground(surface)
                            .setView(scroll)
                            .create()
                    }
                dialog = active
                defaultAnimations = active.window?.attributes?.windowAnimations ?: 0
                active.setOnDismissListener {
                    if (dialog === active) finish(Event.Dismiss(id))
                }
                confirm.setOnClickListener { finish(Event.Tap(id)) }
                cancel.setOnClickListener { finish(Event.Dismiss(id)) }
                return active
            }

            private fun finish(event: Event) {
                val send = consume()
                hide()
                if (send) emit(event)
            }

            override fun hide() {
                val active = dialog ?: return
                dialog = null
                confirm.setOnClickListener(null)
                cancel.setOnClickListener(null)
                active.setOnDismissListener(null)
                active.dismiss()
                (scroll.parent as? ViewGroup)?.removeView(scroll)
            }
        }

    return Widget(anchor, content, render = anchor::render, close = anchor::close)
}

private fun snackbarWidget(
    context: AppCompatActivity,
    id: Int,
    palette: ViewPalette,
    emit: (Event) -> Unit,
): Widget {
    val anchor =
        object : FeedbackAnchor(context) {
            private var snackbar: Snackbar? = null
            private val callback =
                object : Snackbar.Callback() {
                    override fun onDismissed(bar: Snackbar, event: Int) {
                        if (snackbar !== bar) return
                        val send = consume()
                        release()
                        if (send && event != DISMISS_EVENT_ACTION) emit(Event.Dismiss(id))
                    }
                }

            override fun present(state: WidgetState) {
                if (state.text.isEmpty()) {
                    hide()
                    return
                }
                val current = snackbar
                val bar = current ?: Snackbar.make(this, state.text, Snackbar.LENGTH_LONG)
                val enabled = state.enabled && !state.loading
                bar.setText(state.text)
                bar.setAnimationMode(
                    if (feedbackMotion(palette)) BaseTransientBottomBar.ANIMATION_MODE_SLIDE
                    else BaseTransientBottomBar.ANIMATION_MODE_FADE
                )
                bar.setBackgroundTint(palette.get(state.style.background.or(Color.Raised)))
                bar.view.findViewById<TextView>(MaterialR.id.snackbar_text)?.let {
                    palette.applyText(
                        it,
                        state.style.typography.or(Typography.Body),
                        state.style.foreground.or(Color.Text),
                    )
                }
                bar.setAction(state.options.firstOrNull().orEmpty()) {
                    if (snackbar === bar && consume()) {
                        release()
                        emit(Event.Tap(id))
                    }
                }
                bar.view.findViewById<TextView>(MaterialR.id.snackbar_action)?.let {
                    palette.applyText(
                        it,
                        Typography.Label,
                        if (enabled) Color.Accent else Color.Muted,
                    )
                    it.isEnabled = enabled
                }
                if (current == null) {
                    snackbar = bar
                    bar.addCallback(callback).show()
                }
            }

            override fun hide() {
                release()?.dismiss()
            }

            private fun release(): Snackbar? {
                val active = snackbar ?: return null
                snackbar = null
                active.removeCallback(callback)
                active.setAction(null, null)
                return active
            }
        }
    return Widget(anchor, render = anchor::render, close = anchor::close)
}

private fun tooltipWidget(
    context: Context,
    id: Int,
    emit: (Event) -> Unit,
): Widget {
    val button =
        MaterialButton(context).apply {
            isAllCaps = false
            setSingleLine(false)
        }
    val onClick = View.OnClickListener { emit(Event.Tap(id)) }
    return Widget(
        button,
        render = { state ->
            val enabled = state.enabled && !state.loading
            val help = state.text.ifEmpty { state.hint }
            button.text = state.label.ifEmpty { help }
            button.contentDescription = null
            button.tooltipText = help.ifEmpty { null }
            button.setOnClickListener(if (enabled && state.clickable) onClick else null)
            button.isClickable = enabled && state.clickable
            button.isFocusable = enabled
        },
        close = {
            button.tooltipText = null
            button.setOnClickListener(null)
        },
    )
}

private fun progressWidget(context: Context, palette: ViewPalette): Widget {
    val bar =
        LinearProgressIndicator(context).apply {
            max = 100
            trackThickness = palette.dp(4)
            trackCornerRadius = palette.dp(2)
            setPaddingRelative(0, palette.dp(8), 0, palette.dp(8))
        }
    // A native, stationary marker communicates indeterminate work without motion.
    val marker = GradientDrawable().apply { cornerRadius = palette.dp(2).toFloat() }
    val paused = InsetDrawable(marker, 0.375f, 0.4f, 0.375f, 0.4f)
    var original = bar.background
    fun refreshVisibility() {
        if (bar.isIndeterminate) {
            bar.indeterminateDrawable?.setVisible(bar.background !== paused && bar.isShown, false)
        }
    }
    bar.addOnAttachStateChangeListener(
        object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = refreshVisibility()

            override fun onViewDetachedFromWindow(view: View) = Unit
        }
    )
    return Widget(
        bar,
        render = { state ->
            val animate = feedbackMotion(palette)
            val color = palette.get(state.style.foreground.or(Color.Accent))
            bar.setIndicatorColor(color)
            bar.trackColor = palette.get(Color.Subtle)
            if (bar.isIndeterminate != state.loading) bar.isIndeterminate = state.loading
            if (state.loading && !animate) {
                if (bar.background !== paused) original = bar.background
                marker.setColor(color)
                bar.background = paused
            } else if (bar.background === paused) bar.background = original
            refreshVisibility()
            val value = state.value.coerceIn(0, 100)
            if (!state.loading && value != bar.progress) bar.setProgressCompat(value, animate)
            bar.contentDescription = state.label.ifEmpty { state.text }.ifEmpty { null }
            ViewCompat.setStateDescription(bar, state.hint.ifEmpty { null })
        },
    )
}

private class SkeletonView(context: Context, private val palette: ViewPalette) : View(context) {
    private val shape = GradientDrawable()
    private var animator: ValueAnimator? = null
    private var showing = false
    private var still = 0
    private var pulsing = 0
    private var pulseDuration = 0L

    fun render(state: WidgetState) {
        showing = state.showing
        minimumHeight = maxOf(palette.dp(16), palette.dp(state.style.height))
        contentDescription = state.label.ifEmpty { state.text }.ifEmpty { null }
        importantForAccessibility =
            if (contentDescription.isNullOrEmpty()) IMPORTANT_FOR_ACCESSIBILITY_NO
            else IMPORTANT_FOR_ACCESSIBILITY_YES
        val base = palette.get(state.style.background.or(Color.Subtle))
        val pulse = palette.get(Color.Raised)
        val duration = palette.theme.durationMs * 5L
        if (still != base || pulsing != pulse || pulseDuration != duration) {
            stop()
            still = base
            pulsing = pulse
            pulseDuration = duration
        }
        shape.cornerRadius = palette.dp(state.style.radius.takeIf { it > 0 } ?: 10).toFloat()
        refreshPulse()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        shape.setBounds(paddingLeft, paddingTop, width - paddingRight, height - paddingBottom)
        if (!shape.bounds.isEmpty) shape.draw(canvas)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) refreshPulse() else stop()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    private fun refreshPulse() {
        if (
            showing &&
                isAttachedToWindow &&
                isShown &&
                windowVisibility == VISIBLE &&
                pulseDuration > 0 &&
                feedbackMotion(palette)
        ) {
            if (animator == null) {
                animator =
                    ValueAnimator.ofArgb(still, pulsing).apply {
                        duration = pulseDuration
                        repeatCount = ValueAnimator.INFINITE
                        repeatMode = ValueAnimator.REVERSE
                        addUpdateListener {
                            shape.setColor(it.animatedValue as Int)
                            invalidate()
                        }
                        start()
                    }
            }
        } else {
            stop()
        }
    }

    fun stop() {
        animator?.cancel()
        animator = null
        shape.setColor(still)
        invalidate()
    }
}

private fun messageWidget(context: Context, kind: Kind, palette: ViewPalette): Widget {
    val message =
        TextView(context).apply {
            ViewCompat.setAccessibilityHeading(this, true)
            if (kind == Kind.ErrorState)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
    val detail = TextView(context)
    val panel =
        verticalFeedbackLayout(context).apply {
            val inset = palette.dp(16)
            setPaddingRelative(inset, inset, inset, inset)
            addView(message, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(detail, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    return Widget(
        panel,
        render = { state ->
            val foreground = if (kind == Kind.ErrorState) Color.Danger else Color.Text
            palette.applyText(
                message,
                state.style.typography.or(Typography.Section),
                state.style.foreground.or(foreground),
            )
            palette.applyText(detail, Typography.Body, Color.Muted)
            message.showText(state.text.ifEmpty { state.label })
            message.contentDescription =
                state.label.takeIf { it.isNotEmpty() && it != message.text }
            detail.showText(state.hint)
            detail.setPaddingRelative(
                0,
                if (message.visibility == View.VISIBLE) palette.dp(4) else 0,
                0,
                0,
            )
            panel.contentDescription = null
        },
    )
}

private fun verticalFeedbackLayout(context: Context) =
    LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

private fun TextView.showText(value: String) {
    if (!value.contentEquals(text)) text = value
    visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
}

private fun styleAction(
    button: MaterialButton,
    palette: ViewPalette,
    enabled: Boolean,
    primary: Boolean,
) {
    button.isEnabled = enabled
    button.isAllCaps = false
    button.setSingleLine(false)
    button.minimumHeight = palette.dp(palette.theme.controlHeight)
    button.cornerRadius = palette.dp(10)
    val fill = if (enabled && primary) Color.Accent else Color.Subtle
    button.backgroundTintList = ColorStateList.valueOf(palette.get(fill))
    val text = if (!enabled) Color.Muted else if (primary) Color.OnAccent else Color.Text
    palette.applyText(button, Typography.Label, text)
    button.rippleColor = palette.rippleColors(text)
    button.strokeWidth = if (palette.theme.highContrast) palette.dp(2) else 0
    button.strokeColor = ColorStateList.valueOf(palette.get(Color.Outline))
}

private fun feedbackMotion(palette: ViewPalette): Boolean =
    !palette.theme.reducedMotion && ValueAnimator.areAnimatorsEnabled()

private fun Color.or(default: Color): Color = if (this == Color.Inherit) default else this

private fun Typography.or(default: Typography): Typography =
    if (this == Typography.Inherit) default else this
