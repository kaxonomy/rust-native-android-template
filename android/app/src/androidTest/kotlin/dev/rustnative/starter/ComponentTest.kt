package dev.rustnative.starter

import android.graphics.Typeface
import android.os.SystemClock
import android.text.InputType
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.AutoCompleteTextView
import android.widget.CompoundButton
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.children
import androidx.drawerlayout.widget.DrawerLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isPlatformPopup
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.navigation.NavigationView
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import com.google.android.material.tabs.TabLayout
import com.google.android.material.textfield.TextInputLayout
import dev.rustnative.renderer.Easing
import dev.rustnative.renderer.Event
import dev.rustnative.renderer.Font
import dev.rustnative.renderer.Frame
import dev.rustnative.renderer.Kind
import dev.rustnative.renderer.Motion
import dev.rustnative.renderer.NativeViews
import dev.rustnative.renderer.Op
import dev.rustnative.renderer.Property
import dev.rustnative.renderer.Style
import dev.rustnative.renderer.Theme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComponentTest {
    @Test
    fun themeRefreshRetainsEditorFocusAndSelection() = withRenderer {
        mount(
            listOf(Kind.TextField, Kind.PasswordField, Kind.SearchField, Kind.Text),
            Op.SetLabel(2, "Record"),
            properties(2, Property.Hint("Type here")),
            Op.UpdateText(2, "draft"),
            Op.UpdateText(3, "secret"),
            Op.UpdateText(4, "query"),
            Op.UpdateText(5, "Sample"),
        )
        val field = child<TextInputLayout>(0)
        val editor = requireNotNull(field.editText)
        val password = child<TextInputLayout>(1)
        val search = child<TextInputLayout>(2)
        val label = child<TextView>(3)
        assertEquals("Record", field.hint.toString())
        assertEquals("Type here", field.placeholderText.toString())
        assertEquals(TextInputLayout.END_ICON_PASSWORD_TOGGLE, password.endIconMode)
        assertEquals(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            requireNotNull(password.editText).inputType and InputType.TYPE_MASK_VARIATION,
        )
        assertEquals(TextInputLayout.END_ICON_CLEAR_TEXT, search.endIconMode)
        assertNotNull(search.startIconDrawable)
        assertTrue(events.isEmpty())

        apply(Op.RequestFocus(2))
        assertTrue(editor.isFocused)
        editor.append("!")
        editor.setSelection(2, 4)
        assertEquals(listOf(Event.Edit(2, "draft!")), events)
        val oldTextSize = label.textSize
        val oldTextColor = label.currentTextColor
        apply(
            Op.MoveChild(1, 2, 1),
            Op.UpdateText(2, "draft!"),
            Op.SetTheme(theme(text = 0x112233, size = 24)),
        )
        assertSame(field, child<TextInputLayout>(1))
        assertSame(editor, field.editText)
        assertTrue(editor.isFocused)
        assertEquals(2, editor.selectionStart)
        assertEquals(4, editor.selectionEnd)
        assertEquals("draft!", editor.text.toString())
        assertTrue(label.textSize > oldTextSize)
        assertTrue(label.currentTextColor != oldTextColor)
        assertEquals(0xff112233.toInt(), label.currentTextColor)

        val searchEditor = requireNotNull(search.editText)
        assertEquals(
            EditorInfo.IME_ACTION_SEARCH,
            searchEditor.imeOptions and EditorInfo.IME_MASK_ACTION,
        )
        searchEditor.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
        assertEquals(listOf(Event.Edit(2, "draft!"), Event.Tap(4)), events)
    }

    @Test
    fun togglesEmitOneChangeAndOwnerUpdatesStaySilent() = withRenderer {
        mount(
            listOf(Kind.Checkbox, Kind.Switch, Kind.RadioButton),
            Op.UpdateText(2, "Option"),
            properties(2, Property.Checked(true)),
            Op.UpdateText(3, "Mode"),
            Op.UpdateText(4, "Choice"),
        )
        val checkbox = child<CompoundButton>(0)
        val switch = child<CompoundButton>(1)
        val radio = child<CompoundButton>(2)
        assertTrue(checkbox.isChecked)
        assertFalse(switch.isChecked)
        assertFalse(radio.isChecked)
        assertTrue(events.isEmpty())
        checkbox.performClick()
        switch.performClick()
        radio.performClick()
        assertEquals(
            listOf(Event.Toggle(2, false), Event.Toggle(3, true), Event.Toggle(4, true)),
            events,
        )
        events.clear()

        apply(
            properties(2, Property.Checked(true), Property.Enabled(false)),
            properties(3, Property.Checked(false), Property.Loading(true)),
            properties(4, Property.Checked(false)),
        )
        assertTrue(checkbox.isChecked)
        assertFalse(switch.isChecked)
        assertFalse(radio.isChecked)
        assertFalse(checkbox.isEnabled)
        assertFalse(switch.isEnabled)
        // performClick directly exercises the listeners even when Android blocks touch on the View.
        checkbox.performClick()
        switch.performClick()
        assertTrue(events.isEmpty())
    }

    @Test
    fun sliderDistinguishesNativeTouchFromFrameValues() = withRenderer {
        mount(
            listOf(Kind.Slider),
            Op.SetLabel(2, "Level"),
            properties(2, Property.Value(20)),
        )
        val slider = child<Slider>(0)
        assertEquals("Level", slider.contentDescription.toString())
        assertEquals(20f, slider.value, 0f)
        assertTrue(events.isEmpty())
        tapSlider(slider)
        val selected = slider.value.toInt()
        assertTrue("Expected the touch to move the slider, got $selected", selected in 60..95)
        assertEquals(listOf(Event.Select(2, selected)), events)

        apply(properties(2, Property.Value(125), Property.Enabled(false)))
        assertEquals(100f, slider.value, 0f)
        assertFalse(slider.isEnabled)
        tapSlider(slider)
        assertEquals(100f, slider.value, 0f)
        assertEquals(listOf(Event.Select(2, selected)), events)
    }

    @Test
    fun dropdownPublishesTheNativeOptionAndAcceptsReplacedOptions() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var fixture: Fixture
            scenario.onActivity { activity ->
                fixture = Fixture(activity)
                with(fixture) {
                    mount(
                        listOf(Kind.Dropdown),
                        // This separate overlay has no host insets. Tap below the status bar.
                        Op.UpdateStyle(1, Style(padding = 48)),
                        Op.UpdateText(2, "Select one"),
                        properties(2, Property.Options(listOf("Oak", "Pine")), Property.Value(1)),
                    )
                    val dropdown = child<TextInputLayout>(0)
                    val input = dropdown.editText as AutoCompleteTextView
                    assertEquals("Select one", dropdown.hint.toString())
                    assertEquals("Pine", input.text.toString())
                    assertTrue(events.isEmpty())
                }
            }
            try {
                onView(withText("Pine")).perform(click())
                onView(withText("Oak")).inRoot(isPlatformPopup()).perform(click())
                scenario.onActivity {
                    with(fixture) {
                        val input = child<TextInputLayout>(0).editText as AutoCompleteTextView
                        assertEquals(listOf(Event.Select(2, 0)), events)
                        assertFalse(input.isPopupShowing)

                        apply(
                            properties(
                                2,
                                Property.Options(listOf("Maple", "Birch")),
                                Property.Value(0),
                            )
                        )
                        assertEquals("Maple", input.text.toString())
                        assertEquals("Birch", requireNotNull(input.adapter).getItem(1))
                        apply(properties(2, Property.Options(emptyList())))
                        assertFalse(input.isEnabled)
                        assertEquals("", input.text.toString())
                        assertEquals(listOf(Event.Select(2, 0)), events)
                    }
                }
            } finally {
                scenario.onActivity { fixture.close() }
            }
        }
    }

    @Test
    fun contentRendersSpansLocalDrawablesAndAnAccessibleIconAction() = withRenderer {
        mount(
            listOf(Kind.RichText, Kind.Image, Kind.Icon, Kind.Avatar, Kind.Badge, Kind.IconButton),
            Op.UpdateText(2, "**Bold** and *soft* <b>literal</b>"),
            properties(3, Property.Source("icon:layers")),
            Op.SetLabel(3, "Layer diagram"),
            properties(4, Property.Icon("moon")),
            Op.UpdateText(5, "AB"),
            Op.SetLabel(5, "Sample avatar"),
            Op.UpdateText(6, "New"),
            properties(7, Property.Icon("plus")),
            Op.SetLabel(7, "Add sample"),
        )
        val rich = child<TextView>(0).text as Spanned
        assertEquals("Bold and soft <b>literal</b>", rich.toString())
        assertEquals(
            mapOf(Typeface.BOLD to "Bold", Typeface.ITALIC to "soft"),
            rich.getSpans(0, rich.length, StyleSpan::class.java).associate { span ->
                span.style to rich.substring(rich.getSpanStart(span), rich.getSpanEnd(span))
            },
        )
        val image = child<ImageView>(1)
        assertNotNull(image.drawable)
        assertEquals("Layer diagram", image.contentDescription.toString())
        val icon = child<ImageView>(2)
        assertNotNull(icon.drawable)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, icon.importantForAccessibility)
        val avatar = child<FrameLayout>(3)
        val initials = avatar.getChildAt(0) as TextView
        val portrait = avatar.getChildAt(1) as ImageView
        assertEquals("Sample avatar", avatar.contentDescription.toString())
        assertEquals("AB", initials.text.toString())
        assertEquals(View.VISIBLE, initials.visibility)
        assertEquals("New", child<TextView>(4).text.toString())
        val action = child<ImageButton>(5)
        assertEquals("Add sample", action.contentDescription.toString())
        assertNotNull(action.drawable)
        assertTrue(action.width >= dp(48))
        assertTrue(action.height >= dp(48))
        action.performClick()
        assertEquals(listOf(Event.Tap(7)), events)

        apply(properties(5, Property.Source("icon:heart")), Op.UpdateVisibility(3, false))
        assertNull(image.drawable)
        assertNotNull(portrait.drawable)
        assertEquals(View.INVISIBLE, initials.visibility)
        apply(properties(5, Property.Source("icon:missing")), Op.UpdateVisibility(3, true))
        assertNotNull(image.drawable)
        assertNull(portrait.drawable)
        assertEquals(View.VISIBLE, initials.visibility)
        assertEquals(listOf(Event.Tap(7)), events)
    }

    @Test
    fun gridReflowsVisibleChildrenAndPreservesCardIdentity() = withRenderer {
        mount(
            listOf(Kind.Grid),
            properties(2, Property.Value(2)),
            Op.UpdateStyle(2, Style(gap = 10)),
            Op.CreateView(3, Kind.Card),
            properties(3, Property.Clickable(true)),
            Op.CreateView(4, Kind.Text),
            Op.UpdateText(4, "First card"),
            Op.InsertChild(3, 4, 0),
            Op.CreateView(5, Kind.Text),
            Op.UpdateText(5, "Next"),
            Op.CreateView(6, Kind.Text),
            Op.UpdateText(6, "Last"),
            Op.InsertChild(2, 3, 0),
            Op.InsertChild(2, 5, 1),
            Op.InsertChild(2, 6, 2),
        )
        val grid = child<GridLayout>(0)
        val card = grid.getChildAt(0) as LinearLayout
        val next = grid.getChildAt(1)
        val last = grid.getChildAt(2)
        assertNotNull(card.background)
        assertEquals("First card", (card.getChildAt(0) as TextView).text.toString())
        assertEquals(card.top, next.top)
        assertTrue(next.left >= card.right + dp(10))
        assertTrue(last.top >= card.bottom + dp(10))
        card.performClick()
        assertEquals(listOf(Event.Tap(3)), events)

        apply(Op.MoveChild(2, 3, 2), Op.UpdateVisibility(5, false))
        layout()
        assertSame(card, grid.getChildAt(2))
        assertEquals(View.GONE, next.visibility)
        assertEquals(last.top, card.top)
        assertTrue(card.left >= last.right + dp(10))
    }

    @Test
    fun scrollRowStackAndDividerLayOutNativeChildren() = withRenderer {
        mount(
            listOf(Kind.ScrollView),
            Op.CreateView(3, Kind.Column),
            Op.CreateView(4, Kind.Container),
            Op.CreateView(5, Kind.Row),
            Op.CreateView(6, Kind.Text),
            Op.UpdateText(6, "Left"),
            Op.CreateView(7, Kind.Spacer),
            Op.UpdateStyle(7, Style(width = 16)),
            Op.CreateView(8, Kind.Text),
            Op.UpdateText(8, "Right"),
            Op.CreateView(9, Kind.Divider),
            Op.CreateView(10, Kind.Stack),
            Op.CreateView(11, Kind.Text),
            Op.UpdateText(11, "Under"),
            Op.CreateView(12, Kind.Text),
            Op.UpdateText(12, "Over"),
            Op.CreateView(13, Kind.Spacer),
            Op.UpdateStyle(13, Style(height = 900)),
            Op.InsertChild(5, 6, 0),
            Op.InsertChild(5, 7, 1),
            Op.InsertChild(5, 8, 2),
            Op.InsertChild(4, 5, 0),
            Op.InsertChild(4, 9, 1),
            Op.InsertChild(10, 11, 0),
            Op.InsertChild(10, 12, 1),
            Op.InsertChild(3, 4, 0),
            Op.InsertChild(3, 10, 1),
            Op.InsertChild(3, 13, 2),
            Op.InsertChild(2, 3, 0),
        )
        val scroll = child<ScrollView>(0)
        val column = scroll.getChildAt(0) as LinearLayout
        val container = column.getChildAt(0) as LinearLayout
        val row = container.getChildAt(0) as LinearLayout
        assertEquals(dp(16), row.getChildAt(1).width)
        assertEquals(row.getChildAt(0).right + dp(16), row.getChildAt(2).left)
        val divider = container.getChildAt(1)
        assertEquals(dp(1), divider.height)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, divider.importantForAccessibility)
        val stack = column.getChildAt(1) as FrameLayout
        assertEquals(stack.getChildAt(0).top, stack.getChildAt(1).top)
        assertEquals(stack.getChildAt(0).left, stack.getChildAt(1).left)
        apply(Op.ScrollTo(2, dp(100)))
        assertEquals(dp(100), scroll.scrollY)
    }

    @Test
    fun barsAndTabsOnlyChangeSelectionWhenAFrameAppliesIt() = withRenderer {
        val options = listOf("First", "Second", "Third")
        mount(
            listOf(Kind.TopAppBar, Kind.Tabs, Kind.BottomNavigation),
            Op.UpdateText(2, "Sample title"),
            Op.SetLabel(2, "Go up"),
            properties(2, Property.Icon("back")),
            properties(3, Property.Options(options)),
            properties(
                4,
                Property.Options(options),
                Property.Icons(listOf("home", "list", "info")),
            ),
        )
        val toolbar = child<MaterialToolbar>(0)
        val tabs = child<TabLayout>(1)
        val bottom = child<BottomNavigationView>(2)
        val up = toolbar.children.filterIsInstance<ImageButton>().single()
        assertEquals("Sample title", toolbar.title.toString())
        assertEquals("Go up", up.contentDescription.toString())
        assertEquals(0, tabs.selectedTabPosition)
        assertEquals(bottom.menu.getItem(0).itemId, bottom.selectedItemId)
        assertNotNull(bottom.menu.getItem(2).icon)
        assertTrue(events.isEmpty())

        up.performClick()
        val tab = (tabs.getChildAt(0) as ViewGroup).getChildAt(1)
        tab.performClick()
        val bottomId = bottom.menu.getItem(2).itemId
        val destination = requireNotNull(bottom.findViewById<View>(bottomId))
        destination.performClick()
        assertEquals(0, tabs.selectedTabPosition)
        assertEquals(bottom.menu.getItem(0).itemId, bottom.selectedItemId)
        val selections = listOf(Event.Tap(2), Event.Select(3, 1), Event.Select(4, 2))
        assertEquals(selections, events)

        apply(properties(3, Property.Value(1)), properties(4, Property.Value(2)))
        assertEquals(1, tabs.selectedTabPosition)
        assertEquals(bottomId, bottom.selectedItemId)
        apply(properties(2, Property.Enabled(false)), properties(3, Property.Enabled(false)))
        assertFalse(up.isEnabled)
        up.performClick()
        (tabs.getChildAt(0) as ViewGroup).getChildAt(0).performClick()
        assertEquals(selections, events)
    }

    @Test
    fun drawerBackAndMenuSelectionLeaveTheDecisionToTheOwner() = withRenderer {
        mount(
            listOf(Kind.NavigationDrawer),
            Op.SetLabel(2, "Destinations"),
            properties(2, Property.Options(listOf("First", "Second")), Property.Checked(true)),
            Op.CreateView(3, Kind.Text),
            Op.UpdateText(3, "Main area"),
            Op.InsertChild(2, 3, 0),
        )
        val drawer = child<DrawerLayout>(0)
        val content = drawer.getChildAt(0) as LinearLayout
        val menu = drawer.getChildAt(1) as NavigationView
        assertEquals("Main area", (content.getChildAt(0) as TextView).text.toString())
        assertTrue(drawer.isDrawerOpen(menu))
        assertEquals("First", menu.checkedItem?.title.toString())
        assertTrue(events.isEmpty())

        menu.menu.performIdentifierAction(menu.menu.getItem(1).itemId, 0)
        assertEquals("First", menu.checkedItem?.title.toString())
        activity.onBackPressedDispatcher.onBackPressed()
        assertTrue(drawer.isDrawerOpen(menu))
        val actions = listOf(Event.Select(2, 1), Event.Dismiss(2))
        assertEquals(actions, events)
        apply(properties(2, Property.Checked(false), Property.Value(1)))
        assertFalse(drawer.isDrawerOpen(menu))
        assertEquals("Second", menu.checkedItem?.title.toString())
        assertEquals(actions, events)
    }

    @Test
    fun navigationStackRestoresThePreviousEditorsFocus() = withRenderer {
        mount(
            listOf(Kind.NavigationStack),
            Op.CreateView(3, Kind.Column),
            Op.CreateView(4, Kind.TextField),
            Op.UpdateText(4, "retained"),
            Op.CreateView(5, Kind.Button),
            Op.UpdateText(5, "Older action"),
            Op.InsertChild(3, 4, 0),
            Op.InsertChild(3, 5, 1),
            Op.InsertChild(2, 3, 0),
            Op.RequestFocus(4),
        )
        val navigation = child<FrameLayout>(0)
        val older = navigation.getChildAt(0) as LinearLayout
        val editor = requireNotNull((older.getChildAt(0) as TextInputLayout).editText)
        assertTrue(editor.isFocused)
        editor.setSelection(3)
        apply(
            Op.CreateView(6, Kind.TextField),
            Op.InsertChild(2, 6, 1),
            Op.RequestFocus(6),
        )
        val newer = navigation.getChildAt(1) as TextInputLayout
        assertEquals(View.GONE, older.visibility)
        assertTrue(requireNotNull(newer.editText).isFocused)
        older.getChildAt(1).performClick()
        assertTrue(events.isEmpty())

        apply(Op.RemoveChild(2, 6), Op.RemoveView(6))
        assertSame(older, navigation.getChildAt(0))
        assertEquals(View.VISIBLE, older.visibility)
        assertTrue(editor.isFocused)
        assertEquals("retained", editor.text.toString())
        assertEquals(3, editor.selectionStart)
    }

    @Test
    fun feedbackLabelsProgressAndLoadingFollowFrameState() = withRenderer {
        mount(
            listOf(
                Kind.Tooltip,
                Kind.ProgressIndicator,
                Kind.SkeletonLoader,
                Kind.EmptyState,
                Kind.ErrorState,
                Kind.Button,
            ),
            Op.SetLabel(2, "Help"),
            Op.UpdateText(2, "A helpful explanation"),
            properties(2, Property.Clickable(true)),
            Op.SetLabel(3, "Transfer"),
            properties(3, Property.Value(37), Property.Hint("Waiting")),
            Op.SetLabel(4, "Loading preview"),
            Op.UpdateStyle(4, Style(height = 24)),
            Op.StartAnimation(4, Motion.Fade),
            Op.UpdateText(5, "No entries"),
            Op.UpdateText(6, "Cannot load"),
            properties(6, Property.Hint("Try again")),
            Op.UpdateText(7, "Run task"),
            properties(7, Property.Icon("play"), Property.Checked(true)),
        )
        val tooltip = child<TextView>(0)
        val progress = child<LinearProgressIndicator>(1)
        val skeleton = child<View>(2)
        val empty = child<LinearLayout>(3)
        val error = child<LinearLayout>(4)
        val button = child<MaterialButton>(5)
        val icon = button.icon
        assertNotNull(icon)
        assertTrue(button.isChecked)
        assertEquals("Help", tooltip.text.toString())
        assertEquals("A helpful explanation", tooltip.tooltipText.toString())
        assertEquals("Transfer", progress.contentDescription.toString())
        assertEquals("Waiting", ViewCompat.getStateDescription(progress).toString())
        assertEquals(37, progress.progress)
        assertFalse(progress.isIndeterminate)
        assertEquals("Loading preview", skeleton.contentDescription.toString())
        assertEquals(dp(24), skeleton.height)
        assertEquals(1f, skeleton.alpha, 0f)
        assertEquals("No entries", (empty.getChildAt(0) as TextView).text.toString())
        assertEquals(View.GONE, empty.getChildAt(1).visibility)
        val errorTitle = error.getChildAt(0) as TextView
        assertEquals("Cannot load", errorTitle.text.toString())
        assertTrue(ViewCompat.isAccessibilityHeading(errorTitle))
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, errorTitle.accessibilityLiveRegion)
        assertEquals("Try again", (error.getChildAt(1) as TextView).text.toString())
        tooltip.performClick()
        button.performClick()
        assertTrue(button.isChecked)
        val taps = listOf(Event.Tap(2), Event.Tap(7))
        assertEquals(taps, events)

        apply(properties(3, Property.Loading(true)), properties(7, Property.Loading(true)))
        assertTrue(progress.isIndeterminate)
        assertFalse(button.isEnabled)
        assertNotNull(button.icon)
        assertNotSame(icon, button.icon)
        button.performClick()
        assertEquals(taps, events)

        apply(
            properties(3, Property.Loading(false), Property.Value(62)),
            properties(7, Property.Loading(false), Property.Checked(false)),
        )
        assertFalse(progress.isIndeterminate)
        assertEquals(62, progress.progress)
        assertTrue(button.isEnabled)
        assertFalse(button.isChecked)
        assertNotNull(button.icon)
        assertEquals(taps, events)
    }

    private fun withRenderer(test: Fixture.() -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val fixture = Fixture(activity)
                try {
                    fixture.test()
                } finally {
                    fixture.close()
                }
            }
        }
    }

    private class Fixture(val activity: MainActivity) {
        val events = mutableListOf<Event>()
        private val host =
            FrameLayout(activity).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }
        private val renderer = NativeViews(activity, host, { events.add(it) }, { false })
        private var revision = 0

        init {
            activity.addContentView(
                host,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }

        fun mount(kinds: List<Kind>, vararg ops: Op) {
            val root = buildList {
                add(Op.SetTheme(theme()))
                add(Op.CreateView(1, Kind.Screen))
                kinds.forEachIndexed { index, kind ->
                    val id = index + 2
                    add(Op.CreateView(id, kind))
                    add(Op.InsertChild(1, id, index))
                }
                addAll(ops)
                add(Op.ReplaceScreen(1))
            }
            apply(*root.toTypedArray())
            layout()
        }

        fun apply(vararg ops: Op) {
            renderer.apply(
                Frame(1, revision, revision + 1, revision + 1, false, byteArrayOf(), ops.toList())
            )
            revision++
        }

        fun layout() {
            val width = dp(320)
            val height = dp(640)
            host.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            host.layout(0, 0, width, height)
        }

        fun dp(value: Int) = (value * activity.resources.displayMetrics.density + 0.5f).toInt()

        inline fun <reified T : View> child(index: Int): T =
            ((host.getChildAt(0) as ViewGroup).getChildAt(index)) as T

        fun close() {
            renderer.clear()
            (host.parent as? ViewGroup)?.removeView(host)
        }
    }

    private companion object {
        fun properties(id: Int, vararg properties: Property) =
            Op.UpdateProperties(id, properties.toList())

        fun theme(text: Int = 0xeef0f4, size: Int = 16) =
            Theme(
                dark = true,
                highContrast = false,
                reducedMotion = true,
                colors =
                    listOf(
                        0x101012,
                        0x202022,
                        0x303032,
                        0x404042,
                        text,
                        0x99999f,
                        0x75757a,
                        0x8eb0f5,
                        0x061025,
                        0xf89191,
                        0x81d8a4,
                    ),
                fonts = List(7) { Font(size, 400) },
                durationMs = 150,
                easing = Easing.Standard,
                iconSize = 24,
                controlHeight = 48,
            )

        fun tapSlider(slider: Slider) {
            val time = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event =
                    MotionEvent.obtain(
                        time,
                        time,
                        action,
                        slider.width * 0.75f,
                        slider.height * 0.5f,
                        0,
                    )
                try {
                    slider.dispatchTouchEvent(event)
                } finally {
                    event.recycle()
                }
            }
        }
    }
}
