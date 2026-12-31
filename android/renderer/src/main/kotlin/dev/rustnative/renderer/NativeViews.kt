package dev.rustnative.renderer

import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.SpanWatcher
import android.text.Spannable
import android.text.Spanned
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.BaseInputConnection
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.MainThread
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.R as MaterialR
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlin.math.roundToInt

/** Applies native View patches on the main thread. The session owns frame sequencing. */
@MainThread
class NativeViews(
    private val context: AppCompatActivity,
    private val host: FrameLayout,
    private val send: (Event) -> Unit,
    private val pending: (Int) -> Boolean,
) {
    private data class Node(val kind: Kind, val view: View)

    private val nodes = mutableMapOf<Int, Node>()
    private var screen: View? = null

    fun apply(frame: Frame) {
        requireMainThread()
        if (frame.base == 0) clear()
        for (op in frame.operations) {
            when (op) {
                is Op.CreateView -> create(op.id, op.kind)
                is Op.InsertChild -> insert(op.parent, op.id, op.index)
                is Op.UpdateText -> updateText(op.id, op.text)
                is Op.SetLabel -> setLabel(op.id, op.label)
                is Op.ReplaceScreen -> replaceScreen(op.id)
            }
        }
        check(screen != null) { "A rendered frame requires a screen" }
    }

    fun clear() {
        requireMainThread()
        nodes.values.forEach(::detachListeners)
        nodes.clear()
        screen?.let(host::removeView)
        screen = null
    }

    private fun create(id: Int, kind: Kind) {
        require(id > 0 && id !in nodes) { "Invalid new View ID" }
        require(nodes.size < MAX_NODES) { "Too many native Views" }
        val view =
            when (kind) {
                Kind.Screen ->
                    verticalLayout().apply {
                        val inset = dp(20)
                        setPaddingRelative(inset, inset, inset, inset)
                        setBackgroundColor(themeColor(MaterialR.attr.colorSurface))
                        isFocusableInTouchMode = true
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                Kind.ScrollView -> ScrollView(context).apply { isFillViewport = true }
                Kind.Column -> verticalLayout()
                Kind.Text ->
                    TextView(context).apply {
                        setTextAppearance(MaterialR.style.TextAppearance_Material3_BodyLarge)
                        setTextColor(themeColor(MaterialR.attr.colorOnSurface))
                    }
                Kind.Button ->
                    MaterialButton(context).apply {
                        minimumHeight = dp(48)
                        setOnClickListener { send(Event.Tap(id)) }
                    }
                Kind.TextField -> Field(id)
            }
        nodes[id] = Node(kind, view)
    }

    private fun insert(parentId: Int, childId: Int, index: Int) {
        val parent = node(parentId)
        val child = node(childId)
        require(
            parent.kind == Kind.Screen ||
                parent.kind == Kind.ScrollView ||
                parent.kind == Kind.Column
        ) {
            "View kind does not support children"
        }
        val container = parent.view as ViewGroup
        require(child.kind != Kind.Screen && child.view.parent == null) { "Invalid child View" }
        require(index in 0..container.childCount) { "Invalid child index" }
        require(container !is ScrollView || container.childCount == 0) {
            "A scroll View has one child"
        }
        var depth = 1
        var ancestor: View? = container
        while (ancestor != null && ancestor !== host) {
            require(ancestor !== child.view) { "A View cannot contain itself" }
            depth++
            ancestor = ancestor.parent as? View
        }
        requireTreeDepth(child.view, depth)

        val params =
            when (parent.kind) {
                Kind.ScrollView -> FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                Kind.Screen ->
                    if (child.kind == Kind.ScrollView) {
                        LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
                    } else {
                        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                    }
                else ->
                    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                        bottomMargin = dp(12)
                    }
            }
        container.addView(child.view, index, params)
    }

    private fun updateText(id: Int, value: String) {
        when (val view = node(id).view) {
            is Field -> view.updateText(value)
            is TextView -> if (!value.contentEquals(view.text)) view.text = value
            else -> throw IllegalArgumentException("View kind does not support text")
        }
    }

    private fun setLabel(id: Int, label: String) {
        val value = label.takeIf { it.isNotEmpty() }
        val view = node(id).view
        if (view is Field) {
            if (view.hint?.toString() != value) view.hint = value
        } else if (view.contentDescription?.toString() != value) {
            view.contentDescription = value
        }
    }

    private fun replaceScreen(id: Int) {
        val next = node(id)
        require(next.kind == Kind.Screen) { "Invalid screen kind" }
        if (screen === next.view) return
        require(next.view.parent == null) { "Screen is already attached" }

        screen?.let { previous ->
            val iterator = nodes.values.iterator()
            while (iterator.hasNext()) {
                val node = iterator.next()
                if (isInTree(node.view, previous)) {
                    detachListeners(node)
                    iterator.remove()
                }
            }
            host.removeView(previous)
        }
        host.addView(next.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        screen = next.view
    }

    private fun detachListeners(node: Node) {
        when (val view = node.view) {
            is MaterialButton -> view.setOnClickListener(null)
            is Field -> view.detachListeners()
        }
    }

    private fun node(id: Int): Node = requireNotNull(nodes[id]) { "Unknown View ID" }

    private fun verticalLayout() =
        LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).roundToInt()

    private fun themeColor(attribute: Int): Int {
        val attributes = context.obtainStyledAttributes(intArrayOf(attribute))
        return try {
            check(attributes.hasValue(0)) { "Missing Material theme color" }
            attributes.getColor(0, 0)
        } finally {
            attributes.recycle()
        }
    }

    private inner class Field(private val fieldId: Int) :
        TextInputLayout(context), TextWatcher, SpanWatcher {
        private val editor = TextInputEditText(this.context)
        private val editable: Editable
            get() = requireNotNull(editor.text)

        private val lengthFilter = InputFilter.LengthFilter(MAX_EDIT_UNITS)
        private var applyingText = false
        private var deferredText: String? = null
        private val applyDeferred = Runnable { deferredText?.let(::updateText) }

        init {
            editor.isSaveEnabled = false
            editor.minimumHeight = dp(48)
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

        fun updateText(value: String) {
            deferredText = null
            if (pending(fieldId) || value.contentEquals(editable)) return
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

        override fun beforeTextChanged(value: CharSequence, start: Int, count: Int, after: Int) =
            Unit

        override fun onTextChanged(value: CharSequence, start: Int, before: Int, count: Int) = Unit

        override fun afterTextChanged(value: Editable) {
            if (applyingText) return
            // Autofill and accessibility actions can replace the entire Editable.
            if (value.getSpanStart(this) < 0) {
                value.setSpan(this, 0, value.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            }
            deferredText = null
            send(Event.Edit(fieldId, value.toString()))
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
    }

    private companion object {
        const val MAX_NODES = 4096
        const val MAX_DEPTH = 48
        const val MAX_EDIT_UNITS = 2048

        fun requireMainThread() {
            check(Looper.myLooper() === Looper.getMainLooper()) { "Views must be edited on main" }
        }

        fun isInTree(view: View, root: View): Boolean {
            var current: View? = view
            while (current != null) {
                if (current === root) return true
                current = current.parent as? View
            }
            return false
        }

        fun requireTreeDepth(view: View, depth: Int) {
            require(depth <= MAX_DEPTH) { "Native View nesting limit exceeded" }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    requireTreeDepth(view.getChildAt(index), depth + 1)
                }
            }
        }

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
