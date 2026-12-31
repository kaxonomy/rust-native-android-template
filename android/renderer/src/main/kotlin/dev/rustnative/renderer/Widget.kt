package dev.rustnative.renderer

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.CircularProgressIndicatorSpec
import com.google.android.material.progressindicator.DeterminateDrawable
import com.google.android.material.progressindicator.IndeterminateDrawable

internal class Widget(
    val view: View,
    val container: ViewGroup? = null,
    val render: (WidgetState) -> Unit = {},
    val close: () -> Unit = {},
)

internal class WidgetState {
    var text: String = ""
    var label: String = ""
    var hint: String = ""
    var declaredEnabled: Boolean = true
    var enabled: Boolean = true
    var loading: Boolean = false
    var clickable: Boolean = false
    var checked: Boolean = false
    var value: Int = 0
    var options: List<String> = emptyList()
    var icon: String = ""
    var icons: List<String> = emptyList()
    var source: String = ""
    var style: Style = Style()
    var showing: Boolean = false
    val interactive: Boolean
        get() = showing && enabled
}

internal class NativeButton(context: Context, private val palette: ViewPalette) :
    MaterialButton(context) {
    private data class ProgressAppearance(val size: Int, val color: Int, val animated: Boolean)

    private var progress: Drawable? = null
    private var progressAppearance: ProgressAppearance? = null
    private var iconName: String? = null
    private var showProgress = false

    init {
        setToggleCheckedStateOnClick(false)
    }

    fun render(state: WidgetState) {
        if (!state.text.contentEquals(text)) text = state.text
        isChecked = state.checked
        val height = palette.dp(maxOf(palette.theme.controlHeight, state.style.height))
        if (minimumHeight != height) minimumHeight = height
        val size = palette.dp(palette.theme.iconSize)
        if (iconSize != size) iconSize = size
        showProgress = state.loading && state.showing
        if (state.loading) {
            val appearance =
                ProgressAppearance(
                    size,
                    palette.get(Color.OnAccent),
                    !palette.theme.reducedMotion && ValueAnimator.areAnimatorsEnabled(),
                )
            if (progress == null || progressAppearance != appearance) {
                stopProgress()
                val spec =
                    CircularProgressIndicatorSpec(context, null).apply {
                        indicatorSize = size
                        indicatorInset = 0
                        trackThickness = palette.dp(2)
                        indicatorColors = intArrayOf(appearance.color)
                    }
                progress =
                    if (appearance.animated)
                        IndeterminateDrawable.createCircularDrawable(context, spec)
                    else
                        DeterminateDrawable.createCircularDrawable(context, spec).apply {
                            level = 3000
                            jumpToCurrentState()
                        }
                progressAppearance = appearance
                icon = progress
                progress?.setVisible(false, false)
            }
            iconName = null
            updateProgress()
        } else {
            stopProgress()
            progress = null
            progressAppearance = null
            if (iconName != state.icon) {
                iconName = state.icon
                icon = nativeIcon(context, state.icon)
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateProgress()
    }

    override fun onDetachedFromWindow() {
        stopProgress()
        super.onDetachedFromWindow()
    }

    fun close() {
        showProgress = false
        stopProgress()
        progress = null
        icon = null
    }

    private fun updateProgress() {
        val visible = showProgress && isAttachedToWindow
        val indicator = progress ?: return
        if (indicator.isVisible == visible) return
        if (indicator is IndeterminateDrawable<*>) indicator.setVisible(visible, false, visible)
        else indicator.setVisible(visible, false)
    }

    private fun stopProgress() {
        val indicator = progress
        if (indicator is IndeterminateDrawable<*>) indicator.stop()
    }
}
