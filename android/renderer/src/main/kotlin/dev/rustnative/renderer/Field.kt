package dev.rustnative.renderer

import android.content.Context
import android.text.Editable
import android.text.InputFilter
import android.text.SpanWatcher
import android.text.Spannable
import android.text.Spanned
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.BaseInputConnection
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlin.math.roundToInt

internal class NativeTextField(
    context: Context,
    private val host: View,
    private val pending: () -> Boolean,
    private val changed: (String) -> Unit,
) : TextInputLayout(context), TextWatcher, SpanWatcher {
    val editor = TextInputEditText(this.context)
    private val editable: Editable
        get() = requireNotNull(editor.text)

    private val lengthFilter = InputFilter.LengthFilter(MAX_EDIT_UNITS)
    private var applyingText = false
    private var deferredText: String? = null
    private val applyDeferred = Runnable { deferredText?.let(::updateText) }

    init {
        editor.isSaveEnabled = false
        editor.minimumHeight = (48 * resources.displayMetrics.density).roundToInt()
        editor.setSingleLine(true)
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
        editor.addTextChangedListener(this)
        // A composing span can end without a text change.
        editable.setSpan(this, 0, editable.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
    }

    fun setLabels(label: String, hint: String) {
        this.hint = label.ifEmpty { hint }.ifEmpty { null }
        placeholderText = hint.takeIf { it.isNotEmpty() && label.isNotEmpty() && it != label }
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
        editable.removeSpan(this)
    }

    override fun beforeTextChanged(value: CharSequence, start: Int, count: Int, after: Int) = Unit

    override fun onTextChanged(value: CharSequence, start: Int, before: Int, count: Int) = Unit

    override fun afterTextChanged(value: Editable) {
        if (applyingText) return
        // Autofill and accessibility actions can replace the entire Editable.
        if (value.getSpanStart(this) < 0) {
            value.setSpan(this, 0, value.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }
        deferredText = null
        changed(value.toString())
    }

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
