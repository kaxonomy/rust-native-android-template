package dev.rustnative.renderer

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.MainThread
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Applies native View patches on the main thread. The session owns frame sequencing. */
@MainThread
class NativeViews(
    private val context: AppCompatActivity,
    private val host: FrameLayout,
    private val send: (Event) -> Unit,
    private val pending: (Int) -> Boolean,
    private val dispatch: (dev.rustnative.platform.ServiceCall) -> Unit = {
        error("No platform adapter attached")
    },
) {
    private class Node(
        val id: Int,
        val kind: Kind,
        val widget: Widget,
        val token: Any,
        val styleBinding: ViewStyle,
        val emit: (Event) -> Unit,
    ) {
        val view: View
            get() = widget.view

        val minimumWidth = view.minimumWidth
        val minimumHeight = view.minimumHeight

        val state = WidgetState()
        val children = ArrayList<Node>()
        var parent: Node? = null
        var style = Style()
        var appliedStyle = Style()
        var visible = true
        var dirty = true
        var styleDirty = true
        var layoutDirty = false
        var ownsTap = false
        var animation: ObjectAnimator? = null
        var pendingRowsRestore: PendingRowsRestore? = null
    }

    // Respect host resource overrides (for example, a localized or scaled view subtree).
    // Keep the Activity for navigation callbacks and window-scoped overlays.
    private val viewContext = host.context
    private val palette = ViewPalette(viewContext)
    private val nodes = mutableMapOf<Int, Node>()
    private val routeViewports = linkedMapOf<Int, ViewportAnchor>()
    private var screen: Node? = null
    private var applying = false
    private var pendingEditorRestore: PendingEditorRestore? = null

    private data class PendingEditorRestore(
        val anchor: EditorAnchor,
        val editor: EditText,
        val listener: View.OnLayoutChangeListener,
    )

    private data class PendingRowsRestore(
        val anchor: ViewportAnchor.Rows,
        val listener: View.OnLayoutChangeListener,
    )

    fun apply(frame: Frame) {
        requireMainThread()
        check(!applying) { "Cannot apply nested native View frames" }
        if (frame.base != 0 && frame.operations.isEmpty()) return
        val previousFocus = if (frame.base == 0) null else screen?.view?.findFocus()
        val effects = ArrayList<Op>()
        var createdView = false
        var themeChanged = false
        applying = true
        try {
            if (frame.base == 0) {
                clear()
            } else {
                rememberDepartingViewports(frame.operations)
                for (node in nodes.values) {
                    if (node.kind == Kind.NavigationStack)
                        (node.view as NativeStack).rememberFocus()
                }
            }
            for (op in frame.operations) {
                when (op) {
                    is Op.CreateView -> {
                        create(op.id, op.kind)
                        createdView = true
                    }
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
                    is Op.StartAnimation,
                    is Op.Platform -> effects.add(op)
                    is Op.SetTheme -> {
                        palette.setTheme(op.theme)
                        themeChanged = true
                    }
                    is Op.SpliceRows ->
                        requireList(node(op.id)).splice(op.index, op.remove, op.rows)
                }
            }
            val root = checkNotNull(screen) { "A rendered frame requires a screen" }
            for (node in nodes.values) {
                if (node.parent == null)
                    renderTree(node, node === root, true, DEFAULT_STYLE, themeChanged)
            }
            if (createdView) restoreReturningViewports(effects)
            if (
                previousFocus != null &&
                    !previousFocus.isFocused &&
                    previousFocus.isShown &&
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
        cancelEditorRestore()
        routeViewports.clear()
        val obsolete = nodes.values.toList()
        nodes.clear()
        obsolete.forEach(::close)
        screen?.view?.let(host::removeView)
        screen = null
    }

    private fun rememberDepartingViewports(operations: List<Op>) {
        // A child-first removal can detach a viewport's content before removing the viewport.
        for (op in operations) {
            if (op !is Op.RemoveView) continue
            val node = nodes[op.id] ?: continue
            if (!node.state.showing || !node.view.isLaidOut || !node.view.isShown) continue
            val anchor = captureViewport(node) ?: continue
            routeViewports.remove(node.id)
            routeViewports[node.id] = anchor
            if (routeViewports.size > MAX_ROUTE_VIEWPORTS) {
                routeViewports.remove(routeViewports.keys.first())
            }
        }
    }

    private fun restoreReturningViewports(effects: List<Op>) {
        val iterator = routeViewports.values.iterator()
        while (iterator.hasNext()) {
            val anchor = iterator.next()
            val node = nodes[anchor.id] ?: continue
            iterator.remove()
            if (isOnScreen(node) && effects.none { it is Op.ScrollTo && it.id == anchor.id }) {
                restoreViewport(node, anchor)
            }
        }
    }

    /** Captures native positions for the current stable screen and its retained children. */
    fun savePresentation(): Bundle {
        requireMainThread()
        val root = screen ?: return Bundle()
        val mounted = nodes.values.filter(::isOnScreen)
        val viewports =
            mounted
                .asSequence()
                .sortedByDescending { it.state.showing }
                .mapNotNull(::captureViewport)
                .take(PresentationState.MAX_VIEWPORTS)
                .toList()

        val rootFocus = root.view.findFocus()
        val focused =
            mounted.firstOrNull { node ->
                (node.view as? NativeTextField)?.editor?.let {
                    it.isFocused && it.hasWindowFocus()
                } == true
            }
                ?: rootFocus?.let { view ->
                    mounted.firstOrNull { node -> (node.view as? NativeTextField)?.editor === view }
                }
        val editor = if (focused == null) pendingEditorRestore?.anchor else captureEditor(focused)
        return PresentationState(root.id, viewports, editor).toBundle()
    }

    private fun captureViewport(node: Node): ViewportAnchor? =
        when (val view = node.view) {
            is NativeScroll -> ViewportAnchor.Scroll(node.id, view.presentationOffset())
            is VirtualList ->
                node.pendingRowsRestore?.anchor ?: PresentationState.captureRows(node.id, view)
            else -> null
        }

    private fun captureEditor(node: Node): EditorAnchor? {
        val field = editorFor(node) ?: return null
        val start = field.selectionStart
        val end = field.selectionEnd
        return if (start in 0..Wire.MAX_TEXT_BYTES && end in 0..Wire.MAX_TEXT_BYTES) {
            EditorAnchor(node.id, node.kind, start, end)
        } else {
            null
        }
    }

    /** Restores a presentation snapshot after applying the replacement screen's mount frame. */
    fun restorePresentation(saved: Bundle?) {
        requireMainThread()
        val root = screen ?: return
        val presentation = PresentationState.fromBundle(saved) ?: return
        if (presentation.rootId != root.id) return
        cancelEditorRestore()

        presentation.editor?.let(::scheduleEditorRestore)
        for (anchor in presentation.viewports) {
            val node = nodes[anchor.id]?.takeIf(::isOnScreen) ?: continue
            restoreViewport(node, anchor)
        }
    }

    private fun restoreViewport(node: Node, anchor: ViewportAnchor) {
        when (anchor) {
            is ViewportAnchor.Scroll -> (node.view as? NativeScroll)?.scrollToOffset(anchor.offset)
            is ViewportAnchor.Rows ->
                (node.view as? VirtualList)?.let { restoreRows(node, it, anchor) }
        }
    }

    private fun restoreRows(node: Node, list: VirtualList, anchor: ViewportAnchor.Rows) {
        clearPendingRows(node)
        val restored = PresentationState.restoreRows(anchor, list) ?: return
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            clearPendingRows(node)
        }
        node.pendingRowsRestore = PendingRowsRestore(restored, listener)
        list.addOnLayoutChangeListener(listener)
    }

    private fun clearPendingRows(node: Node) {
        val restore = node.pendingRowsRestore ?: return
        node.pendingRowsRestore = null
        node.view.removeOnLayoutChangeListener(restore.listener)
    }

    private fun scheduleEditorRestore(anchor: EditorAnchor) {
        val node = nodes[anchor.id]?.takeIf { it.kind == anchor.kind } ?: return
        val editor = editorFor(node) ?: return
        if (editor.isLaidOut && !editor.isLayoutRequested) {
            restoreEditor(anchor, editor)
        } else {
            val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                cancelEditorRestore()
                restoreEditor(anchor, editor)
            }
            pendingEditorRestore = PendingEditorRestore(anchor, editor, listener)
            editor.addOnLayoutChangeListener(listener)
        }
    }

    private fun restoreEditor(anchor: EditorAnchor, editor: EditText) {
        val node = nodes[anchor.id] ?: return
        if (node.kind != anchor.kind || editorFor(node) !== editor || !editor.requestFocus()) return
        val text = editor.text ?: return
        val start = selectionBoundary(text, anchor.start)
        val end = selectionBoundary(text, anchor.end)
        editor.setSelection(start, end)
    }

    private fun cancelEditorRestore() {
        val restore = pendingEditorRestore ?: return
        pendingEditorRestore = null
        restore.editor.removeOnLayoutChangeListener(restore.listener)
    }

    private fun editorFor(node: Node): EditText? {
        if (
            (node.kind != Kind.TextField && node.kind != Kind.SearchField) ||
                !node.state.interactive ||
                !isOnScreen(node)
        ) {
            return null
        }
        return (node.view as? NativeTextField)?.editor
    }

    private fun isOnScreen(node: Node): Boolean {
        var root = node
        while (root.parent != null) root = checkNotNull(root.parent)
        return root === screen
    }

    private fun create(id: Int, kind: Kind) {
        require(id > 0 && id !in nodes) { "Invalid new View ID" }
        require(nodes.size < Wire.MAX_NODES) { "Too many native Views" }
        val token = Any()
        val emit: (Event) -> Unit = { event ->
            val current = nodes[id]
            if (
                current != null && current.token === token && !applying && current.state.interactive
            ) {
                send(event)
            }
        }
        val widget = makeWidget(kind, id, emit)
        val background =
            when (kind) {
                Kind.Screen,
                Kind.TopAppBar,
                Kind.BottomNavigation,
                Kind.Tabs -> Color.Surface
                Kind.Card -> Color.Raised
                Kind.Divider -> Color.Outline
                else -> Color.Transparent
            }
        val binding =
            ViewStyle(
                widget.view,
                palette,
                background,
                defaultTypography = Typography.Body.takeIf { kind == Kind.Text },
                defaultForeground = Color.Text.takeIf { kind == Kind.Text },
                defaultRadius = if (kind == Kind.Card) 16 else 0,
                defaultButtonStyle = kind == Kind.Button,
            )
        nodes[id] = Node(id, kind, widget, token, binding, emit)
    }

    private fun makeWidget(kind: Kind, id: Int, emit: (Event) -> Unit): Widget =
        when (kind) {
            Kind.Screen ->
                containerWidget(
                    NativeLinear(viewContext, LinearLayout.VERTICAL).apply {
                        isFocusableInTouchMode = true
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                )
            Kind.ScrollView -> containerWidget(NativeScroll(viewContext))
            Kind.Column,
            Kind.Container,
            Kind.Card -> containerWidget(NativeLinear(viewContext, LinearLayout.VERTICAL))
            Kind.Row -> containerWidget(NativeLinear(viewContext, LinearLayout.HORIZONTAL))
            Kind.Stack,
            Kind.NavigationStack -> containerWidget(NativeStack(viewContext))
            Kind.Grid -> containerWidget(NativeGrid(viewContext))
            Kind.Text -> {
                val text = TextView(viewContext)
                Widget(
                    text,
                    render = { state ->
                        if (!state.text.contentEquals(text.text)) text.text = state.text
                    },
                )
            }
            Kind.Button -> {
                val button = NativeButton(viewContext, palette)
                Widget(button, render = button::render, close = button::close)
            }
            Kind.TextField,
            Kind.PasswordField,
            Kind.SearchField -> {
                val field =
                    NativeTextField(
                        viewContext,
                        host,
                        kind,
                        { pending(id) },
                        { emit(Event.Tap(id)) },
                    ) {
                        emit(Event.Edit(id, it))
                    }
                Widget(
                    field,
                    render = { field.render(it, palette) },
                    close = field::detachListeners,
                )
            }
            Kind.Spacer,
            Kind.Divider ->
                Widget(
                    View(viewContext).apply {
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                )
            Kind.VirtualizedList -> {
                val list = VirtualList(viewContext, id, emit, palette)
                Widget(list, close = list::close)
            }
            Kind.RichText,
            Kind.Image,
            Kind.Icon,
            Kind.Avatar,
            Kind.Badge,
            Kind.IconButton -> contentWidget(viewContext, kind, id, palette, emit)
            Kind.Checkbox,
            Kind.Switch,
            Kind.RadioButton,
            Kind.Slider,
            Kind.Dropdown -> inputWidget(viewContext, kind, id, palette, emit)
            Kind.TopAppBar,
            Kind.BottomNavigation,
            Kind.NavigationDrawer,
            Kind.Tabs -> navigationWidget(context, kind, id, palette, emit)
            Kind.Dialog,
            Kind.BottomSheet,
            Kind.Snackbar,
            Kind.Tooltip,
            Kind.ProgressIndicator,
            Kind.SkeletonLoader,
            Kind.EmptyState,
            Kind.ErrorState -> feedbackWidget(context, kind, id, palette, emit)
        }

    private fun containerWidget(view: ViewGroup): Widget = Widget(view, container = view)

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
        if (parent.kind == Kind.Grid) parent.layoutDirty = true
        parent.children.add(index, child)
        child.parent = parent
    }

    private fun removeChild(parentId: Int, childId: Int) {
        val parent = node(parentId)
        val child = node(childId)
        require(child.parent === parent) { "View is not a child of the given parent" }
        requireContainer(parent).removeView(child.view)
        parent.children.remove(child)
        if (parent.kind == Kind.Grid) parent.layoutDirty = true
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
        if (container is Reorderable) {
            container.move(child.view, index)
        } else {
            val params = child.view.layoutParams
            container.removeView(child.view)
            container.addView(child.view, index, params)
        }
        if (parent.kind == Kind.Grid) parent.layoutDirty = true
        parent.children.removeAt(from)
        parent.children.add(index, child)
    }

    private fun removeView(id: Int) {
        val node = node(id)
        require(node.parent == null && node.children.isEmpty()) {
            "Remove a View after detaching it and its children"
        }
        nodes.remove(id)
        if (pendingEditorRestore?.anchor?.id == id) cancelEditorRestore()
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
        routeViewports.clear()
        screen?.view?.let(host::removeView)
        host.addView(next.view, screenLayout(next.style))
        screen = next
    }

    private fun updateText(id: Int, value: String) {
        val node = node(id)
        require(
            isTextual(node.kind) ||
                when (node.kind) {
                    Kind.Avatar,
                    Kind.IconButton,
                    Kind.Dialog,
                    Kind.BottomSheet,
                    Kind.Snackbar -> true
                    else -> false
                }
        ) {
            "View kind does not support text"
        }
        if (node.state.text == value && node.view !is NativeTextField) return
        node.state.text = value
        node.dirty = true
    }

    private fun setLabel(id: Int, label: String) {
        val node = node(id)
        if (node.state.label == label) return
        node.state.label = label
        node.dirty = true
    }

    private fun updateProperties(node: Node, properties: List<Property>) {
        val state = node.state
        for (property in properties) {
            when (property) {
                is Property.Enabled -> state.declaredEnabled = property.value
                is Property.Clickable -> state.clickable = property.value
                is Property.Checked -> {
                    state.checked = property.value
                    (node.view as? NativeButton)?.isCheckable = true
                }
                is Property.Loading -> state.loading = property.value
                is Property.Value -> {
                    if (node.kind == Kind.Grid) {
                        require(property.value in 0..8) { "Invalid grid column count" }
                        node.layoutDirty = node.layoutDirty || state.value != property.value
                    }
                    state.value = property.value
                }
                is Property.Hint -> state.hint = property.value
                is Property.Icon -> state.icon = property.value
                is Property.Icons -> state.icons = property.value
                is Property.Options -> state.options = property.value
                is Property.Source -> state.source = property.value
                is Property.Heading -> ViewCompat.setAccessibilityHeading(node.view, property.value)
                is Property.Live ->
                    node.view.accessibilityLiveRegion =
                        if (property.value) View.ACCESSIBILITY_LIVE_REGION_POLITE
                        else View.ACCESSIBILITY_LIVE_REGION_NONE
            }
        }
        node.dirty = true
    }

    private fun bindClick(node: Node): Boolean {
        val clickable = node.kind == Kind.Button || (node.state.clickable && supportsTap(node.kind))
        if (node.ownsTap == clickable) return false
        node.ownsTap = clickable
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
        return true
    }

    private fun updateVisibility(node: Node, visible: Boolean) {
        if (node.visible == visible) return
        node.visible = visible
        if (node.parent?.kind == Kind.Grid) node.parent?.layoutDirty = true
    }

    private fun updateStyle(node: Node, style: Style) {
        val old = node.style
        if (old == style) return
        node.style = style
        node.dirty = true
        node.styleDirty = true
        if (
            old.width != style.width ||
                old.height != style.height ||
                old.margin != style.margin ||
                old.weight != style.weight
        ) {
            node.parent?.let { parent ->
                if (parent.kind == Kind.Grid) parent.layoutDirty = true
                else node.view.layoutParams = childLayout(parent, node)
            }
            if (screen === node) node.view.layoutParams = screenLayout(style)
        }
        if (old.align != style.align || old.gap != style.gap) node.layoutDirty = true
    }

    private fun renderTree(
        node: Node,
        parentShowing: Boolean,
        parentEnabled: Boolean,
        inherited: Style,
        theme: Boolean,
    ) {
        val state = node.state
        val showing = parentShowing && node.visible
        val enabled = parentEnabled && state.declaredEnabled && !state.loading
        if ((!showing || !enabled) && pendingEditorRestore?.anchor?.id == node.id) {
            cancelEditorRestore()
        }
        val visibilityChanged = state.showing != showing
        val enabledChanged = state.enabled != enabled
        state.showing = showing
        state.enabled = enabled
        val nativeVisible =
            node.visible &&
                (node.parent?.kind != Kind.NavigationStack ||
                    node.parent?.children?.lastOrNull() === node)
        val visibility = if (nativeVisible) View.VISIBLE else View.GONE
        if (node.view.visibility != visibility) node.view.visibility = visibility

        val style = node.style
        val foreground =
            if (style.foreground == Color.Inherit) inherited.foreground else style.foreground
        val typography =
            if (style.typography == Typography.Inherit) inherited.typography else style.typography
        val effective =
            when {
                style.foreground == foreground && style.typography == typography -> style
                !node.styleDirty &&
                    state.style.foreground == foreground &&
                    state.style.typography == typography -> state.style
                else -> style.copy(foreground = foreground, typography = typography)
            }
        val inheritedChange = effective != state.style
        state.style = effective
        if (node.styleDirty) {
            node.styleBinding.apply(node.appliedStyle, style)
            if (isTextual(node.kind) && node.view !is TextView && node.view !is NativeTextField) {
                if (node.appliedStyle.width != style.width) {
                    node.view.minimumWidth = maxOf(node.minimumWidth, palette.dp(style.width))
                }
                if (node.appliedStyle.height != style.height) {
                    node.view.minimumHeight = maxOf(node.minimumHeight, palette.dp(style.height))
                }
            }
            node.appliedStyle = style
        }

        val clickChanged = bindClick(node)
        if (node.dirty || visibilityChanged || enabledChanged || inheritedChange || theme) {
            if (node.view.isEnabled != enabled) node.view.isEnabled = enabled
            bindLabel(node)
            node.widget.render(state)
        }
        if (node.styleDirty || inheritedChange || theme || clickChanged) {
            node.styleBinding.refresh(
                style,
                inherited.foreground.takeUnless { it == Color.Inherit } ?: Color.Text,
                inherited.typography.takeUnless { it == Typography.Inherit } ?: Typography.Body,
            )
            if (theme && node.view is VirtualList) (node.view as VirtualList).refreshTheme()
        }
        if (!showing || palette.theme.reducedMotion) stopAnimation(node)
        if (node.layoutDirty) updateChildLayouts(node)
        if (theme && node.kind == Kind.IconButton && node.parent?.kind != Kind.Grid) {
            node.parent?.let { node.view.layoutParams = childLayout(it, node) }
        }
        node.dirty = false
        node.styleDirty = false
        node.layoutDirty = false

        for (child in node.children) {
            val active = node.kind != Kind.NavigationStack || child === node.children.last()
            renderTree(child, showing && active, enabled, effective, theme)
        }
        if (node.kind == Kind.NavigationStack) {
            val page = node.children.lastOrNull()?.takeIf { it.state.showing }
            (node.view as NativeStack).showPage(page?.view)
        }
    }

    private fun bindLabel(node: Node) {
        if (!usesCoreLabel(node.kind)) return
        val label = node.state.label.ifEmpty { null }
        if (node.kind == Kind.Screen) {
            ViewCompat.setAccessibilityPaneTitle(node.view, label)
        } else if (node.view.contentDescription?.toString() != label) {
            node.view.contentDescription = label
        }
    }

    private fun updateChildLayouts(node: Node) {
        val grid = node.widget.container as? NativeGrid
        if (grid != null) {
            grid.position(
                node.state.value.takeIf { it > 0 } ?: 2,
                palette.dp(node.style.gap),
                node.children.map { GridChild(it.view, it.style, it.visible, isTextual(it.kind)) },
                palette,
            )
        } else {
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
        val container = parent.widget.container
        if (container is NativeGrid) return GridLayout.LayoutParams()
        if (
            child.kind == Kind.Dialog ||
                child.kind == Kind.BottomSheet ||
                child.kind == Kind.Snackbar
        ) {
            return if (container is LinearLayout) LinearLayout.LayoutParams(0, 0)
            else FrameLayout.LayoutParams(0, 0)
        }
        val weighted = style.weight > 0 && container is LinearLayout
        val text = isTextual(child.kind)
        val fixed =
            child.kind == Kind.Icon || child.kind == Kind.Avatar || child.kind == Kind.IconButton
        val autoWidth =
            when {
                child.kind == Kind.Spacer -> 0
                child.kind == Kind.Divider && row -> palette.dp(1)
                weighted && row && !text -> 0
                row || fixed -> WRAP_CONTENT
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
                (child.kind == Kind.ScrollView ||
                    child.kind == Kind.VirtualizedList ||
                    child.kind == Kind.NavigationDrawer ||
                    child.kind == Kind.NavigationStack)
        val touch = child.kind == Kind.IconButton
        val width =
            if (text) autoWidth
            else
                sizeOr(
                    if (touch && style.width != 0) maxOf(style.width, palette.theme.controlHeight)
                    else style.width,
                    autoWidth,
                )
        val height =
            if (fillsScreen) 0
            else if (text) autoHeight
            else
                sizeOr(
                    if (touch && style.height != 0) maxOf(style.height, palette.theme.controlHeight)
                    else style.height,
                    if (parent.kind == Kind.NavigationStack) MATCH_PARENT else autoHeight,
                )
        val params =
            if (container is LinearLayout) {
                LinearLayout.LayoutParams(
                    width,
                    height,
                    if (fillsScreen) 1f else style.weight.toFloat(),
                )
            } else {
                val gravity =
                    if (parent.kind == Kind.Stack || parent.kind == Kind.NavigationStack) {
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
                if (node.state.interactive) {
                    val target = (node.view as? NativeTextField)?.editor ?: node.view
                    target.isFocusableInTouchMode = true
                    target.requestFocus()
                }
            }
            is Op.ScrollTo -> {
                require(op.position >= 0) { "Invalid scroll position" }
                val node = node(op.id)
                when (val view = node.view) {
                    is NativeScroll -> if (node.state.showing) view.scrollToOffset(op.position)
                    is VirtualList -> if (node.state.showing) view.scrollToPosition(op.position)
                    else -> throw IllegalArgumentException("View does not support scrolling")
                }
            }
            is Op.StartAnimation -> {
                val node = node(op.id)
                if (node.state.showing) startAnimation(node, op.motion)
            }
            is Op.Platform -> dispatch(op.call)
            else -> error("Expected an effect operation")
        }
    }

    private fun startAnimation(node: Node, motion: Motion) {
        stopAnimation(node)
        val theme = palette.theme
        if (theme.reducedMotion || theme.durationMs == 0 || !ValueAnimator.areAnimatorsEnabled())
            return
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
                duration = theme.durationMs.toLong()
                interpolator =
                    when (theme.easing) {
                        Easing.Linear -> LinearInterpolator()
                        Easing.Standard -> PathInterpolator(0.2f, 0f, 0f, 1f)
                        Easing.Emphasized -> PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
                    }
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
        clearPendingRows(node)
        if (node.ownsTap) node.view.setOnClickListener(null)
        node.widget.close()
    }

    private fun node(id: Int): Node = requireNotNull(nodes[id]) { "Unknown View ID" }

    internal interface Reorderable {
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
        private var activePage: View? = null
        private val focusByPage = WeakHashMap<View, WeakReference<View>>()

        fun rememberFocus() {
            val page = activePage ?: return
            page.findFocus()?.let { focusByPage[page] = WeakReference(it) }
        }

        fun showPage(page: View?) {
            if (activePage === page) return
            activePage = page
            if (page != null) {
                val focus = focusByPage[page]?.get()
                if (focus != null && focus.isShown && isWithin(focus, page)) focus.requestFocus()
            }
        }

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

        // ScrollView measures its direct child with UNSPECIFIED height, even for a
        // declared fixed size. Honor fixed-height non-text children before filling.
        override fun measureChildWithMargins(
            child: View,
            parentWidthMeasureSpec: Int,
            widthUsed: Int,
            parentHeightMeasureSpec: Int,
            heightUsed: Int,
        ) {
            val params = child.layoutParams as MarginLayoutParams
            if (params.height <= 0) {
                super.measureChildWithMargins(
                    child,
                    parentWidthMeasureSpec,
                    widthUsed,
                    parentHeightMeasureSpec,
                    heightUsed,
                )
                return
            }
            val inset =
                paddingLeft + paddingRight + params.leftMargin + params.rightMargin + widthUsed
            child.measure(
                getChildMeasureSpec(parentWidthMeasureSpec, inset, params.width),
                MeasureSpec.makeMeasureSpec(params.height, MeasureSpec.EXACTLY),
            )
        }

        fun presentationOffset(): Int =
            (offset ?: scrollY).coerceIn(0, PresentationState.MAX_SCROLL)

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
        const val MAX_ROUTE_VIEWPORTS = 16
        val DEFAULT_STYLE = Style()

        fun selectionBoundary(text: CharSequence, offset: Int): Int {
            val index = offset.coerceAtMost(text.length)
            return if (
                index > 0 &&
                    index < text.length &&
                    text[index - 1].isHighSurrogate() &&
                    text[index].isLowSurrogate()
            ) {
                index - 1
            } else {
                index
            }
        }

        fun requireMainThread() {
            check(Looper.myLooper() === Looper.getMainLooper()) { "Views must be edited on main" }
        }

        fun requireContainer(node: Node): ViewGroup =
            requireNotNull(node.widget.container) { "View kind does not support children" }

        fun supportsTap(kind: Kind): Boolean =
            when (kind) {
                Kind.Screen,
                Kind.ScrollView,
                Kind.Column,
                Kind.Container,
                Kind.Row,
                Kind.Stack,
                Kind.Grid,
                Kind.Card,
                Kind.NavigationStack,
                Kind.Spacer,
                Kind.Divider,
                Kind.Text,
                Kind.RichText,
                Kind.Image,
                Kind.Icon,
                Kind.Avatar,
                Kind.Badge,
                Kind.EmptyState,
                Kind.ErrorState,
                Kind.ProgressIndicator,
                Kind.SkeletonLoader,
                Kind.VirtualizedList -> true
                else -> false
            }

        fun usesCoreLabel(kind: Kind): Boolean =
            when (kind) {
                Kind.Screen,
                Kind.ScrollView,
                Kind.Column,
                Kind.Container,
                Kind.Row,
                Kind.Stack,
                Kind.Grid,
                Kind.Card,
                Kind.NavigationStack,
                Kind.Spacer,
                Kind.Divider,
                Kind.Text,
                Kind.Button,
                Kind.VirtualizedList -> true
                else -> false
            }

        fun isTextual(kind: Kind): Boolean =
            when (kind) {
                Kind.Text,
                Kind.RichText,
                Kind.Button,
                Kind.TextField,
                Kind.PasswordField,
                Kind.SearchField,
                Kind.Checkbox,
                Kind.Switch,
                Kind.RadioButton,
                Kind.Dropdown,
                Kind.Badge,
                Kind.Tooltip,
                Kind.TopAppBar,
                Kind.BottomNavigation,
                Kind.Tabs,
                Kind.EmptyState,
                Kind.ErrorState -> true
                else -> false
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
