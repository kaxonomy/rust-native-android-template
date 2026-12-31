package dev.rustnative.renderer

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.MainThread
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import com.google.android.material.R as MaterialR
import com.google.android.material.button.MaterialButton

/** Applies native View patches on the main thread. The session owns frame sequencing. */
@MainThread
class NativeViews(
    private val context: AppCompatActivity,
    private val host: FrameLayout,
    private val send: (Event) -> Unit,
    private val pending: (Int) -> Boolean,
) {
    private class Node(
        val id: Int,
        val kind: Kind,
        val view: View,
        val token: Any,
        val styleBinding: ViewStyle,
        val emit: (Event) -> Unit,
    ) {
        val children = ArrayList<Node>()
        var parent: Node? = null
        var style = Style()
        var label = ""
        var hint = ""
        var enabled = true
        var clickable = false
        var loading = false
        var animation: ObjectAnimator? = null
    }

    private val palette = ViewPalette(context)
    private val nodes = mutableMapOf<Int, Node>()
    private var screen: Node? = null
    private var applying = false

    fun apply(frame: Frame) {
        requireMainThread()
        check(!applying) { "Cannot apply nested native View frames" }
        val previousFocus = if (frame.base == 0) null else screen?.view?.findFocus()
        val effects = ArrayList<Op>()
        applying = true
        try {
            if (frame.base == 0) clear()
            for (op in frame.operations) {
                when (op) {
                    is Op.CreateView -> create(op.id, op.kind)
                    is Op.InsertChild -> insert(op.parent, op.id, op.index)
                    is Op.UpdateText -> updateText(op.id, op.text)
                    is Op.SetLabel -> setLabel(op.id, op.label)
                    is Op.ReplaceScreen -> replaceScreen(op.id)
                    is Op.RemoveView -> removeView(op.id)
                    is Op.RemoveChild -> removeChild(op.parent, op.id)
                    is Op.MoveChild -> moveChild(op.parent, op.id, op.index)
                    is Op.UpdateProperties -> updateProperties(node(op.id), op.properties)
                    is Op.UpdateVisibility -> updateVisibility(node(op.id), op.visible)
                    is Op.UpdateStyle -> updateStyle(node(op.id), op.style)
                    is Op.RequestFocus,
                    is Op.ScrollTo,
                    is Op.StartAnimation -> effects.add(op)
                    is Op.SpliceRows ->
                        requireList(node(op.id)).splice(op.index, op.remove, op.rows)
                }
            }
            val root = checkNotNull(screen) { "A rendered frame requires a screen" }
            if (
                previousFocus != null &&
                    !previousFocus.isFocused &&
                    isWithin(previousFocus, root.view)
            ) {
                previousFocus.requestFocus()
            }
            effects.forEach(::applyEffect)
        } finally {
            applying = false
        }
    }

    fun clear() {
        requireMainThread()
        nodes.values.forEach(::close)
        nodes.clear()
        screen?.view?.let(host::removeView)
        screen = null
    }

    private fun create(id: Int, kind: Kind) {
        require(id > 0 && id !in nodes) { "Invalid new View ID" }
        require(nodes.size < Wire.MAX_NODES) { "Too many native Views" }
        val token = Any()
        val emit: (Event) -> Unit = { event ->
            val current = nodes[id]
            if (
                current != null &&
                    current.token === token &&
                    !applying &&
                    current.view.isEnabled &&
                    current.view.isShown &&
                    isMounted(current)
            ) {
                send(event)
            }
        }
        val defaultBackground =
            when (kind) {
                Kind.Screen -> Color.Surface
                Kind.Divider -> Color.Outline
                else -> Color.Transparent
            }
        val view =
            when (kind) {
                Kind.Screen ->
                    NativeLinear(context, LinearLayout.VERTICAL).apply {
                        setBackgroundColor(palette.get(defaultBackground))
                        isFocusableInTouchMode = true
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                Kind.ScrollView -> NativeScroll(context)
                Kind.Column,
                Kind.Container -> NativeLinear(context, LinearLayout.VERTICAL)
                Kind.Row -> NativeLinear(context, LinearLayout.HORIZONTAL)
                Kind.Stack -> NativeStack(context)
                Kind.Text ->
                    TextView(context).apply {
                        setTextAppearance(MaterialR.style.TextAppearance_Material3_BodyLarge)
                        setTextColor(palette.get(Color.Text))
                    }
                Kind.Button -> MaterialButton(context).apply { minimumHeight = palette.dp(48) }
                Kind.TextField ->
                    NativeTextField(context, host, { pending(id) }) { emit(Event.Edit(id, it)) }
                Kind.Spacer ->
                    View(context).apply {
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                Kind.Divider ->
                    View(context).apply {
                        setBackgroundColor(palette.get(defaultBackground))
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                Kind.VirtualizedList -> VirtualList(context, id, emit)
                else -> throw IllegalArgumentException("Unsupported native View kind")
            }
        val node = Node(id, kind, view, token, ViewStyle(view, palette, defaultBackground), emit)
        nodes[id] = node
        if (kind == Kind.Button) bindClick(node)
    }

    private fun insert(parentId: Int, childId: Int, index: Int) {
        val parent = node(parentId)
        val child = node(childId)
        val container = requireContainer(parent)
        require(child.kind != Kind.Screen && child.parent == null && child.view.parent == null) {
            "Invalid child View"
        }
        require(index in 0..parent.children.size) { "Invalid child index" }
        require(parent.kind != Kind.ScrollView || parent.children.isEmpty()) {
            "A scroll View has one child"
        }
        var depth = 1
        var ancestor: Node? = parent
        while (ancestor != null) {
            require(ancestor !== child) { "A View cannot contain itself" }
            depth++
            ancestor = ancestor.parent
        }
        requireTreeDepth(child, depth)
        container.addView(child.view, index, childLayout(parent, child))
        parent.children.add(index, child)
        child.parent = parent
    }

    private fun removeChild(parentId: Int, childId: Int) {
        val parent = node(parentId)
        val child = node(childId)
        require(child.parent === parent) { "View is not a child of the given parent" }
        requireContainer(parent).removeView(child.view)
        parent.children.remove(child)
        child.parent = null
    }

    private fun moveChild(parentId: Int, childId: Int, index: Int) {
        val parent = node(parentId)
        val child = node(childId)
        require(child.parent === parent && index in parent.children.indices) {
            "Invalid child move"
        }
        val from = parent.children.indexOf(child)
        if (from == index) return
        val container = requireContainer(parent)
        check(container is Reorderable) { "Container does not support reordering" }
        container.move(child.view, index)
        parent.children.removeAt(from)
        parent.children.add(index, child)
    }

    private fun removeView(id: Int) {
        val node = node(id)
        require(node.parent == null && node.children.isEmpty()) {
            "Remove a View after detaching it and its children"
        }
        nodes.remove(id)
        close(node)
        if (screen === node) {
            host.removeView(node.view)
            screen = null
        }
    }

    private fun replaceScreen(id: Int) {
        val next = node(id)
        require(next.kind == Kind.Screen && next.parent == null) { "Invalid screen kind" }
        if (screen === next) return
        require(next.view.parent == null) { "Screen is already attached" }
        screen?.view?.let(host::removeView)
        host.addView(next.view, screenLayout(next.style))
        screen = next
    }

    private fun updateText(id: Int, value: String) {
        when (val view = node(id).view) {
            is NativeTextField -> view.updateText(value)
            is TextView -> if (!value.contentEquals(view.text)) view.text = value
            else -> throw IllegalArgumentException("View kind does not support text")
        }
    }

    private fun setLabel(id: Int, label: String) {
        val node = node(id)
        if (node.label == label) return
        node.label = label
        when (val view = node.view) {
            is NativeTextField -> view.setLabels(label, node.hint)
            else -> view.contentDescription = label.ifEmpty { null }
        }
    }

    private fun updateProperties(node: Node, properties: List<Property>) {
        val view = node.view
        for (property in properties) {
            when (property) {
                is Property.Enabled -> node.enabled = property.value
                is Property.Clickable -> {
                    if (node.clickable != property.value) {
                        node.clickable = property.value
                        bindClick(node)
                    }
                }
                is Property.Checked ->
                    if (view is MaterialButton) {
                        view.isCheckable = true
                        view.setToggleCheckedStateOnClick(false)
                        view.isChecked = property.value
                    }
                is Property.Loading -> node.loading = property.value
                is Property.Hint ->
                    if (view is NativeTextField && node.hint != property.value) {
                        node.hint = property.value
                        view.setLabels(node.label, node.hint)
                    }
                is Property.Heading -> ViewCompat.setAccessibilityHeading(view, property.value)
                is Property.Live ->
                    view.accessibilityLiveRegion =
                        if (property.value) {
                            View.ACCESSIBILITY_LIVE_REGION_POLITE
                        } else {
                            View.ACCESSIBILITY_LIVE_REGION_NONE
                        }
                // These properties are consumed by components introduced after the core renderer.
                is Property.Value,
                is Property.Icon,
                is Property.Options,
                is Property.Source -> Unit
            }
        }
        val enabled = node.enabled && !node.loading
        if (view.isEnabled != enabled) view.isEnabled = enabled
    }

    private fun bindClick(node: Node) {
        val clickable = node.kind == Kind.Button || node.clickable
        val view = node.view
        view.setOnClickListener(
            if (clickable) View.OnClickListener { node.emit(Event.Tap(node.id)) } else null
        )
        view.isClickable = clickable
        if (node.kind == Kind.Spacer || node.kind == Kind.Divider || node.kind == Kind.Screen) {
            view.importantForAccessibility =
                if (clickable) View.IMPORTANT_FOR_ACCESSIBILITY_YES
                else View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    private fun updateVisibility(node: Node, visible: Boolean) {
        val visibility = if (visible) View.VISIBLE else View.GONE
        if (node.view.visibility == visibility) return
        node.view.visibility = visibility
        if (!visible) stopAnimation(node)
    }

    private fun updateStyle(node: Node, style: Style) {
        val old = node.style
        if (old == style) return
        node.style = style
        node.styleBinding.apply(old, style)
        if (
            old.width != style.width ||
                old.height != style.height ||
                old.margin != style.margin ||
                old.weight != style.weight
        ) {
            val parent = node.parent
            if (parent != null) node.view.layoutParams = childLayout(parent, node)
            if (screen === node) node.view.layoutParams = screenLayout(style)
        }
        if (old.align != style.align && (node.kind == Kind.Stack || node.kind == Kind.Row)) {
            for (child in node.children) child.view.layoutParams = childLayout(node, child)
        }
    }

    private fun screenLayout(style: Style) =
        FrameLayout.LayoutParams(
                sizeOr(style.width, MATCH_PARENT),
                sizeOr(style.height, MATCH_PARENT),
            )
            .apply {
                val margin = palette.dp(style.margin)
                setMargins(margin, margin, margin, margin)
            }

    private fun childLayout(parent: Node, child: Node): ViewGroup.MarginLayoutParams {
        val style = child.style
        val row = parent.kind == Kind.Row
        val weighted = style.weight > 0 && parent.view is LinearLayout
        val text =
            child.kind == Kind.Text || child.kind == Kind.Button || child.kind == Kind.TextField
        val autoWidth =
            when {
                child.kind == Kind.Spacer -> 0
                child.kind == Kind.Divider && row -> palette.dp(1)
                weighted && row && !text -> 0
                row -> WRAP_CONTENT
                else -> MATCH_PARENT
            }
        val autoHeight =
            when {
                child.kind == Kind.Spacer -> 0
                child.kind == Kind.Divider -> if (row) MATCH_PARENT else palette.dp(1)
                weighted && !row && !text -> 0
                (row || parent.kind == Kind.Stack) && parent.style.align == Align.Stretch ->
                    MATCH_PARENT
                else -> WRAP_CONTENT
            }
        val fillsScreen =
            parent.kind == Kind.Screen &&
                style.height == 0 &&
                style.weight == 0 &&
                (child.kind == Kind.ScrollView || child.kind == Kind.VirtualizedList)
        val width = if (text) autoWidth else sizeOr(style.width, autoWidth)
        val height =
            if (fillsScreen) 0 else if (text) autoHeight else sizeOr(style.height, autoHeight)
        val params =
            if (parent.view is LinearLayout) {
                LinearLayout.LayoutParams(
                    width,
                    height,
                    if (fillsScreen) 1f else style.weight.toFloat(),
                )
            } else {
                val gravity =
                    if (parent.kind == Kind.Stack) {
                        ViewStyle.horizontalGravity(parent.style.align) or
                            ViewStyle.verticalGravity(parent.style.align)
                    } else {
                        -1
                    }
                FrameLayout.LayoutParams(width, height, gravity)
            }
        val margin = palette.dp(style.margin)
        params.setMargins(margin, margin, margin, margin)
        return params
    }

    private fun sizeOr(dp: Int, fallback: Int): Int = if (dp == 0) fallback else palette.dp(dp)

    private fun applyEffect(op: Op) {
        when (op) {
            is Op.RequestFocus -> {
                val node = node(op.id)
                if (isMounted(node)) {
                    val target = (node.view as? NativeTextField)?.editor ?: node.view
                    target.isFocusableInTouchMode = true
                    target.requestFocus()
                }
            }
            is Op.ScrollTo -> {
                require(op.position >= 0) { "Invalid scroll position" }
                val node = node(op.id)
                when (val view = node.view) {
                    is NativeScroll -> if (isMounted(node)) view.scrollToOffset(op.position)
                    is VirtualList -> if (isMounted(node)) view.scrollToPosition(op.position)
                    else -> throw IllegalArgumentException("View does not support scrolling")
                }
            }
            is Op.StartAnimation -> {
                val node = node(op.id)
                if (isMounted(node) && node.view.isShown) startAnimation(node, op.motion)
            }
            else -> error("Expected an effect operation")
        }
    }

    private fun startAnimation(node: Node, motion: Motion) {
        stopAnimation(node)
        if (!ValueAnimator.areAnimatorsEnabled()) return
        val values =
            when (motion) {
                Motion.Fade -> arrayOf(PropertyValuesHolder.ofFloat(View.ALPHA, 0f, 1f))
                Motion.Slide ->
                    arrayOf(
                        PropertyValuesHolder.ofFloat(
                            View.TRANSLATION_Y,
                            palette.dp(16).toFloat(),
                            0f,
                        )
                    )
                Motion.Pulse ->
                    arrayOf(
                        PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.04f, 1f),
                        PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.04f, 1f),
                    )
            }
        node.animation =
            ObjectAnimator.ofPropertyValuesHolder(node.view, *values).apply {
                duration = 180
                start()
            }
    }

    private fun stopAnimation(node: Node) {
        node.animation?.cancel() ?: return
        node.animation = null
        node.view.alpha = 1f
        node.view.translationY = 0f
        node.view.scaleX = 1f
        node.view.scaleY = 1f
    }

    private fun close(node: Node) {
        stopAnimation(node)
        node.view.setOnClickListener(null)
        when (val view = node.view) {
            is NativeTextField -> view.detachListeners()
            is VirtualList -> view.close()
        }
    }

    private fun isMounted(node: Node): Boolean {
        var root = node
        while (root.parent != null) root = checkNotNull(root.parent)
        return root === screen && root.view.parent === host
    }

    private fun node(id: Int): Node = requireNotNull(nodes[id]) { "Unknown View ID" }

    private interface Reorderable {
        fun move(view: View, index: Int)
    }

    private class NativeLinear(context: Context, axis: Int) : LinearLayout(context), Reorderable {
        init {
            orientation = axis
        }

        override fun move(view: View, index: Int) {
            val params = view.layoutParams
            detachViewFromParent(view)
            attachViewToParent(view, index, params)
            requestLayout()
            invalidate()
        }
    }

    private class NativeStack(context: Context) : FrameLayout(context), Reorderable {
        override fun move(view: View, index: Int) {
            val params = view.layoutParams
            detachViewFromParent(view)
            attachViewToParent(view, index, params)
            requestLayout()
            invalidate()
        }
    }

    private class NativeScroll(context: Context) : ScrollView(context) {
        private var offset: Int? = null

        init {
            isFillViewport = true
        }

        fun scrollToOffset(value: Int) {
            if (isLaidOut && !isLayoutRequested) {
                offset = null
                scrollWithinContent(value)
            } else {
                offset = value
                requestLayout()
            }
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            offset?.let(::scrollWithinContent)
            offset = null
        }

        private fun scrollWithinContent(value: Int) {
            val child = getChildAt(0) ?: return
            val margins = child.layoutParams as MarginLayoutParams
            val contentHeight = child.height + margins.topMargin + margins.bottomMargin
            scrollTo(0, value.coerceAtMost(contentHeight))
        }
    }

    private companion object {
        fun requireMainThread() {
            check(Looper.myLooper() === Looper.getMainLooper()) { "Views must be edited on main" }
        }

        fun requireContainer(node: Node): ViewGroup =
            when (val view = node.view) {
                is NativeLinear -> view
                is NativeStack -> view
                is NativeScroll -> view
                else -> throw IllegalArgumentException("View kind does not support children")
            }

        fun requireList(node: Node): VirtualList =
            requireNotNull(node.view as? VirtualList) { "Rows require a virtualized list" }

        fun requireTreeDepth(node: Node, depth: Int) {
            require(depth <= Wire.MAX_DEPTH) { "Native View nesting limit exceeded" }
            for (child in node.children) requireTreeDepth(child, depth + 1)
        }

        fun isWithin(view: View, root: View): Boolean {
            var current: View? = view
            while (current != null) {
                if (current === root) return true
                current = current.parent as? View
            }
            return false
        }
    }
}
