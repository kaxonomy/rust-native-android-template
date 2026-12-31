package dev.rustnative.renderer

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color as AndroidColor
import android.graphics.drawable.InsetDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.children
import androidx.drawerlayout.widget.DrawerLayout
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.navigation.NavigationView
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.tabs.TabLayout

internal fun navigationWidget(
    context: AppCompatActivity,
    kind: Kind,
    id: Int,
    palette: ViewPalette,
    emit: (Event) -> Unit,
): Widget =
    when (kind) {
        Kind.TopAppBar -> topAppBar(context, palette) { emit(Event.Tap(id)) }
        Kind.BottomNavigation -> bottomNavigation(context, palette) { emit(Event.Select(id, it)) }
        Kind.NavigationDrawer ->
            navigationDrawer(context, palette, { emit(Event.Select(id, it)) }) {
                emit(Event.Dismiss(id))
            }
        Kind.Tabs -> tabs(context, palette) { emit(Event.Select(id, it)) }
        else -> error("Unsupported navigation View kind $kind")
    }

private fun topAppBar(context: Context, palette: ViewPalette, tap: () -> Unit): Widget {
    val view = MaterialToolbar(context)
    var icon = ""
    var interactive = false
    view.setNavigationOnClickListener { if (interactive) tap() }
    return Widget(
        view,
        render = { state ->
            interactive = state.interactive
            val foreground = state.style.foreground.orDefault(Color.Text)
            val typography = state.style.typography.orDefault(Typography.Title)
            view.minimumHeight = palette.dp(maxOf(56, palette.theme.controlHeight))
            view.setNavigationIconTint(palette.get(if (interactive) foreground else Color.Muted))
            if (icon != state.icon) {
                icon = state.icon
                view.navigationIcon = nativeIcon(context, icon)
            }
            view.navigationContentDescription =
                if (view.navigationIcon == null) null
                else
                    state.label.ifEmpty {
                        if (icon == "back") {
                            context.getString(R.string.native_navigate_up)
                        } else state.text
                    }
            if (view.title?.toString() != state.text) view.title = state.text
            view.children.filterIsInstance<ImageButton>().firstOrNull()?.apply {
                isEnabled = interactive
                minimumWidth = palette.dp(48)
                minimumHeight = palette.dp(48)
            }
            view.children.filterIsInstance<TextView>().firstOrNull()?.let { title ->
                title.maxLines = 2
                title.ellipsize = TextUtils.TruncateAt.END
                palette.applyText(title, typography, foreground)
                ViewCompat.setAccessibilityHeading(title, true)
            }
        },
        close = { view.setNavigationOnClickListener(null) },
    )
}

private fun bottomNavigation(
    context: Context,
    palette: ViewPalette,
    select: (Int) -> Unit,
): Widget {
    val view =
        BottomNavigationView(context).apply {
            isSaveEnabled = false
            labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
            isItemHorizontalTranslationEnabled = false
            setLabelFontScalingEnabled(true)
            setLabelMaxLines(3)
            setItemTextAppearanceActiveBoldEnabled(false)
            elevation = 0f
            // The Activity host already applies system bars and cutout insets.
            ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets -> insets }
        }
    val destinations = DestinationMenu(context, view.menu)
    var applyingSelection = false
    var interactive = false
    var reselectionAction: ReselectionAction? = null
    fun updateReselectionAction(item: View?, title: CharSequence?) {
        val previous = reselectionAction
        if (previous?.item === item && previous?.title == title) return
        previous?.let { ViewCompat.removeAccessibilityAction(it.item, it.id) }
        reselectionAction =
            if (item != null && title != null) {
                // Material removes ACTION_CLICK from the selected item's accessibility node.
                val actionId =
                    ViewCompat.addAccessibilityAction(item, title) { target, _ ->
                        !applyingSelection &&
                            interactive &&
                            target.isSelected &&
                            target.isEnabled &&
                            target.performClick()
                    }
                ReselectionAction(item, title, actionId)
            } else null
    }
    view.setOnItemSelectedListener { item ->
        if (!applyingSelection && interactive) select(item.order)
        applyingSelection
    }
    view.setOnItemReselectedListener { item ->
        if (!applyingSelection && interactive) select(item.order)
    }
    return Widget(
        view,
        render = { state ->
            interactive = state.interactive
            val options = state.options.take(5)
            val selection = if (state.value in options.indices) state.value else 0
            val colors =
                palette.selectionColors(state.style.foreground, android.R.attr.state_checked)
            view.minimumHeight =
                if (options.isEmpty()) 0 else palette.dp(maxOf(64, palette.theme.controlHeight))
            view.itemIconSize = palette.dp(palette.theme.iconSize)
            view.itemIconTintList = colors
            view.itemTextColor = colors
            view.itemActiveIndicatorColor = palette.solid(Color.Raised)
            view.isItemActiveIndicatorEnabled = palette.navigationMotion()
            view.itemRippleColor = palette.rippleColors(Color.Accent)
            applyingSelection = true
            try {
                destinations.update(options, state.icons, selection, interactive)
                if (options.isNotEmpty()) {
                    val item = view.menu.getItem(selection)
                    if (view.selectedItemId != item.itemId) view.selectedItemId = item.itemId
                }
            } finally {
                applyingSelection = false
            }
            val typography = state.style.typography.orDefault(Typography.Caption)
            val items = view.menuViewGroup.children
            items.forEach { item ->
                item.minimumHeight = palette.dp(palette.theme.controlHeight)
                item.forEachText { label ->
                    palette.applyFont(label, typography)
                    label.ellipsize = TextUtils.TruncateAt.END
                }
            }
            val selectedItem = items.firstOrNull { it.isSelected && it.isEnabled }
            updateReselectionAction(
                selectedItem,
                selectedItem?.let { view.menu.findItem(it.id)?.title },
            )
            view.contentDescription = state.label.ifEmpty { null }
        },
        close = {
            updateReselectionAction(null, null)
            view.setOnItemSelectedListener(null)
            view.setOnItemReselectedListener(null)
        },
    )
}

private data class ReselectionAction(val item: View, val title: CharSequence, val id: Int)

private fun navigationDrawer(
    context: AppCompatActivity,
    palette: ViewPalette,
    select: (Int) -> Unit,
    dismiss: () -> Unit,
): Widget {
    val view =
        NavigationDrawerLayout(context).apply {
            isSaveEnabled = false
            drawerElevation = 0f
            setScrimColor(AndroidColor.argb(144, 0, 0, 0))
        }
    val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    val menu =
        DrawerPanel(context).apply {
            isSaveEnabled = false
            itemMaxLines = 3
            elevation = 0f
            isTopInsetScrimEnabled = false
            isBottomInsetScrimEnabled = false
            isStartInsetScrimEnabled = false
            isEndInsetScrimEnabled = false
            ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets -> insets }
        }
    view.addView(content, DrawerLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    view.addView(menu, DrawerLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT, GravityCompat.START))
    view.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, menu)
    val destinations = DestinationMenu(context, menu.menu)
    val menuRows = menu.children.filterIsInstance<RecyclerView>().firstOrNull()
    var typography = Typography.Label
    val rowListener =
        object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(row: View) {
                row.forEachText { palette.applyFont(it, typography) }
            }

            override fun onChildViewDetachedFromWindow(row: View) = Unit
        }
    menuRows?.addOnChildAttachStateChangeListener(rowListener)
    var open = false
    var interactive = false
    val back =
        object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = dismiss()
        }
    context.onBackPressedDispatcher.addCallback(context, back)
    val listener =
        object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerClosed(drawerView: View) {
                back.isEnabled = false
                if (open && interactive) {
                    view.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, menu)
                    dismiss()
                }
            }
        }
    view.addDrawerListener(listener)
    menu.setNavigationItemSelectedListener { item ->
        if (open && interactive) select(item.order)
        false
    }
    return Widget(
        view,
        container = content,
        render = { state ->
            interactive = state.interactive
            val animate = state.showing && palette.navigationMotion()
            val colors =
                palette.selectionColors(state.style.foreground, android.R.attr.state_checked)
            menu.backgroundTintList = palette.solid(state.style.background.orDefault(Color.Surface))
            menu.itemIconTintList = colors
            menu.itemTextColor = colors
            val itemBackground = menu.itemBackground?.mutate()
            val indicator = (itemBackground as? InsetDrawable)?.drawable
            if (indicator is MaterialShapeDrawable) {
                indicator.fillColor =
                    ColorStateList(
                        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                        intArrayOf(palette.get(Color.Raised), AndroidColor.TRANSPARENT),
                    )
                menu.itemBackground = itemBackground
            }
            menu.setItemIconSize(palette.dp(palette.theme.iconSize))
            menu.setItemVerticalPadding(
                palette.dp(
                    maxOf(12, (palette.theme.controlHeight - palette.theme.iconSize + 1) / 2)
                )
            )
            menu.isEnabled = interactive
            menu.animateBack = animate
            typography = state.style.typography.orDefault(Typography.Label)
            menuRows?.forEachText { palette.applyFont(it, typography) }
            val selection = state.value.takeIf { it in state.options.indices } ?: -1
            destinations.update(state.options, state.icons, selection, interactive)
            if (selection >= 0) menu.setCheckedItem(menu.menu.getItem(selection))
            else menu.checkedItem?.isChecked = false
            view.setDrawerTitle(GravityCompat.START, state.label.ifEmpty { null })
            val wasOpen = open
            open = state.showing && state.checked
            if (
                open &&
                    (!wasOpen ||
                        view.getDrawerLockMode(menu) == DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
            ) {
                view.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED, menu)
                view.openDrawer(menu, animate && interactive)
            }
            if (!open && wasOpen && !animate) view.closeDrawer(menu, false)
            val lock =
                when {
                    !open -> DrawerLayout.LOCK_MODE_LOCKED_CLOSED
                    !interactive -> DrawerLayout.LOCK_MODE_LOCKED_OPEN
                    else -> DrawerLayout.LOCK_MODE_UNLOCKED
                }
            if (view.getDrawerLockMode(menu) != lock) view.setDrawerLockMode(lock, menu)
            back.isEnabled = open && interactive
        },
        close = {
            back.remove()
            view.removeDrawerListener(listener)
            menuRows?.removeOnChildAttachStateChangeListener(rowListener)
            menu.setNavigationItemSelectedListener(null)
            view.closeDrawer(menu, false)
        },
    )
}

private class NavigationDrawerLayout(context: Context) : DrawerLayout(context) {
    // Drawers occupy the available viewport. DrawerLayout requires exact measure specs.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(exact(widthMeasureSpec), exact(heightMeasureSpec))
    }

    private fun exact(spec: Int): Int =
        MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(spec), MeasureSpec.EXACTLY)
}

private class DrawerPanel(context: Context) : NavigationView(context) {
    var animateBack = true

    override fun startBackProgress(backEvent: BackEventCompat) {
        if (isEnabled && animateBack) super.startBackProgress(backEvent)
    }

    override fun updateBackProgress(backEvent: BackEventCompat) {
        if (isEnabled && animateBack) super.updateBackProgress(backEvent)
    }

    override fun handleBackInvoked() {
        if (!isEnabled) return
        if (animateBack) super.handleBackInvoked()
        else (parent as? DrawerLayout)?.closeDrawer(this, false)
    }
}

private fun tabs(context: Context, palette: ViewPalette, select: (Int) -> Unit): Widget {
    val view =
        ControlledTabs(context, select).apply {
            isSaveEnabled = false
            tabMode = TabLayout.MODE_AUTO
            isTabIndicatorFullWidth = false
        }
    return Widget(
        view,
        render = { state ->
            view.interactive = state.interactive
            view.setSelectedTabIndicatorColor(palette.get(Color.Accent))
            view.tabRippleColor = palette.rippleColors(Color.Accent)
            view.contentDescription = state.label.ifEmpty { null }
            view.minimumHeight = palette.dp(palette.theme.controlHeight)
            val typography = state.style.typography.orDefault(Typography.Label)
            val colors =
                palette.selectionColors(state.style.foreground, android.R.attr.state_selected)
            if (view.tabCount != state.options.size) {
                view.removeAllTabs()
                repeat(state.options.size) {
                    val label =
                        TextView(context).apply {
                            gravity = Gravity.CENTER
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                            isDuplicateParentStateEnabled = true
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        }
                    view.addTab(view.newTab().setCustomView(label), false)
                }
            }
            val tabViews = view.getChildAt(0) as ViewGroup
            state.options.forEachIndexed { index, option ->
                val tab = checkNotNull(view.getTabAt(index))
                val label = tab.customView as TextView
                if (label.text.toString() != option) {
                    label.text = option
                    tab.setContentDescription(option)
                }
                palette.applyFont(label, typography)
                label.setTextColor(colors)
                tabViews.getChildAt(index).apply {
                    isEnabled = state.interactive
                    minimumHeight = palette.dp(palette.theme.controlHeight)
                }
            }
            val next = view.getTabAt(state.value.takeIf { it in state.options.indices } ?: 0)
            view.applySelection(
                next,
                palette.navigationMotion(),
            )
        },
        close = { view.interactive = false },
    )
}

private class ControlledTabs(context: Context, private val select: (Int) -> Unit) :
    TabLayout(context) {
    var interactive = false

    override fun selectTab(tab: Tab?, updateIndicator: Boolean) {
        if (interactive && tab != null && tab.position != selectedTabPosition) select(tab.position)
    }

    fun applySelection(tab: Tab?, animate: Boolean) {
        if (tab?.position == selectedTabPosition) return
        super.selectTab(tab, animate)
        if (!animate && tab != null) setScrollPosition(tab.position, 0f, true)
    }
}

/**
 * The wire identifies destinations by position. Retain their native IDs while the positions exist.
 */
private class DestinationMenu(private val context: Context, private val menu: Menu) {
    private var lastIcons = emptyList<String>()
    private var lastSelected = -1

    fun update(options: List<String>, icons: List<String>, selected: Int, enabled: Boolean) {
        while (menu.size() > options.size) menu.removeItem(menu.getItem(menu.size() - 1).itemId)
        val previousSize = menu.size()
        options.forEachIndexed { index, title ->
            val item: MenuItem =
                if (index < previousSize) menu.getItem(index)
                else menu.add(Menu.NONE, View.generateViewId(), index, title).setCheckable(true)
            if (item.title != title) item.title = title
            val icon = icons.getOrNull(index).orEmpty()
            val checked = index == selected
            if (
                index >= previousSize ||
                    icon != lastIcons.getOrNull(index).orEmpty() ||
                    checked != (index == lastSelected)
            ) {
                item.icon = nativeIcon(context, icon, checked)
            }
            if (item.isEnabled != enabled) item.isEnabled = enabled
        }
        lastIcons = icons
        lastSelected = selected
    }
}

private fun View.forEachText(bind: (TextView) -> Unit) {
    when (this) {
        is TextView -> bind(this)
        is ViewGroup -> children.forEach { it.forEachText(bind) }
    }
}

private fun Color.orDefault(fallback: Color): Color = if (this == Color.Inherit) fallback else this

private fun Typography.orDefault(fallback: Typography): Typography =
    if (this == Typography.Inherit) fallback else this

private fun ViewPalette.solid(color: Color): ColorStateList = ColorStateList.valueOf(get(color))

private fun ViewPalette.selectionColors(inactive: Color, selectedState: Int): ColorStateList =
    ColorStateList(
        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(selectedState), intArrayOf()),
        intArrayOf(get(Color.Muted), get(Color.Accent), get(inactive.orDefault(Color.Text))),
    )

private fun ViewPalette.navigationMotion(): Boolean =
    !theme.reducedMotion && theme.durationMs > 0 && ValueAnimator.areAnimatorsEnabled()
