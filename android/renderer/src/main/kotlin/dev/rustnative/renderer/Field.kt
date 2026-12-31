package dev.rustnative.renderer

import android.content.Context
import android.content.res.ColorStateList
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.SpanWatcher
import android.text.Spannable
import android.text.Spanned
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

internal class NativeTextField(
    context: Context,
    private val host: View,
    private val kind: Kind,
    private val pending: () -> Boolean,
    private val submitted: () -> Unit,
    private val changed: (String) -> Unit,
) : TextInputLayout(context), TextWatcher {
    val editor = TextInputEditText(this.context)
    private val editable: Editable
        get() = requireNotNull(editor.text)

    private val lengthFilter = InputFilter.LengthFilter(MAX_EDIT_UNITS)
    private var applyingText = false
    private var deferredText: String? = null
    private val applyDeferred = Runnable { deferredText?.let(::updateText) }
    private var currentIcon: Pair<String, Int>? = null

    // A TextWatcher installed as a span would also receive Editable text events.
    // Observe only composition here, keeping a single TextView listener for edits.
    private val compositionWatcher =
        object : SpanWatcher {
            override fun onSpanAdded(text: Spannable, span: Any, start: Int, end: Int) = Unit

            override fun onSpanChanged(
                text: Spannable,
                span: Any,
                oldStart: Int,
                oldEnd: Int,
                newStart: Int,
                newEnd: Int,
            ) = Unit

            override fun onSpanRemoved(text: Spannable, span: Any, start: Int, end: Int) {
                if (deferredText != null && BaseInputConnection.getComposingSpanStart(text) < 0) {
                    host.removeCallbacks(applyDeferred)
                    host.post(applyDeferred)
                }
            }
        }

    init {
        boxBackgroundMode = BOX_BACKGROUND_OUTLINE
        editor.isSaveEnabled = false
        editor.setSingleLine(true)
        when (kind) {
            Kind.PasswordField -> {
                editor.inputType =
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                editor.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            }
            Kind.SearchField -> {
                editor.imeOptions = EditorInfo.IME_ACTION_SEARCH
                editor.setOnEditorActionListener { _, action, _ ->
                    if (action != EditorInfo.IME_ACTION_SEARCH) false
                    else {
                        submitted()
                        true
                    }
                }
            }
            else -> Unit
        }
        editor.filters =
            editor.filters +
                InputFilter { source, start, end, dest, destStart, destEnd ->
                    if (applyingText) {
                        null
                    } else {
                        val limited =
                            lengthFilter.filter(source, start, end, dest, destStart, destEnd)
                        val candidate = buildString {
                            append(dest, 0, destStart)
                            if (limited == null) append(source, start, end) else append(limited)
                            append(dest, destEnd, dest.length)
                        }
                        if (isValidUtf16(candidate)) limited
                        else dest.subSequence(destStart, destEnd)
                    }
                }
        addView(editor, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (kind == Kind.PasswordField) endIconMode = END_ICON_PASSWORD_TOGGLE
        if (kind == Kind.SearchField) endIconMode = END_ICON_CLEAR_TEXT
        editor.addTextChangedListener(this)
        // A composing span can end without a text change.
        editable.setSpan(compositionWatcher, 0, editable.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
    }

    fun render(state: WidgetState, palette: ViewPalette) {
        val minimumHeight = palette.dp(palette.theme.controlHeight)
        if (editor.minimumHeight != minimumHeight) editor.minimumHeight = minimumHeight
        val label = state.label.ifEmpty { state.hint }.ifEmpty { null }
        if (hint?.toString() != label) hint = label
        val placeholder =
            state.hint.takeIf { it.isNotEmpty() && state.label.isNotEmpty() && it != label }
        if (placeholderText?.toString() != placeholder) placeholderText = placeholder

        val name = state.icon.ifEmpty { if (kind == Kind.SearchField) "search" else "" }
        val tint = palette.get(Color.Muted)
        if (currentIcon != (name to tint)) {
            currentIcon = name to tint
            startIconDrawable = nativeIcon(context, name)
            setStartIconTintList(ColorStateList.valueOf(tint))
            isStartIconCheckable = false
        }
        updateText(state.text)
    }

    fun updateText(value: String) {
        deferredText = null
        if (pending() || value.contentEquals(editable)) return
        if (BaseInputConnection.getComposingSpanStart(editable) >= 0) {
            deferredText = value
            return
        }

        // Retain the untouched ranges so the Editable can keep selection in place.
        val before = editable.toString()
        val prefix = before.commonPrefixWith(value).length
        val suffix = before.substring(prefix).commonSuffixWith(value.substring(prefix)).length
        applyingText = true
        try {
            editable.replace(
                prefix,
                before.length - suffix,
                value,
                prefix,
                value.length - suffix,
            )
        } finally {
            applyingText = false
        }
    }

    fun detachListeners() {
        deferredText = null
        host.removeCallbacks(applyDeferred)
        editor.removeTextChangedListener(this)
        editor.setOnEditorActionListener(null)
        editable.removeSpan(compositionWatcher)
    }

    override fun beforeTextChanged(value: CharSequence, start: Int, count: Int, after: Int) = Unit

    override fun onTextChanged(value: CharSequence, start: Int, before: Int, count: Int) = Unit

    override fun afterTextChanged(value: Editable) {
        if (applyingText) return
        // Autofill and accessibility actions can replace the entire Editable.
        if (value.getSpanStart(compositionWatcher) < 0) {
            value.setSpan(compositionWatcher, 0, value.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }
        deferredText = null
        changed(value.toString())
    }

    private companion object {
        const val MAX_EDIT_UNITS = 2048

        fun isValidUtf16(value: String): Boolean {
            var index = 0
            while (index < value.length) {
                val codePoint = value.codePointAt(index)
                if (codePoint in 0xd800..0xdfff) return false
                index += Character.charCount(codePoint)
            }
            return true
        }
    }
}
