package dev.rustnative.starter

import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import android.text.Layout
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.slider.Slider
import dev.rustnative.renderer.Easing
import dev.rustnative.renderer.Event
import dev.rustnative.renderer.Font
import dev.rustnative.renderer.Frame
import dev.rustnative.renderer.Kind
import dev.rustnative.renderer.NativeViews
import dev.rustnative.renderer.Op
import dev.rustnative.renderer.Property
import dev.rustnative.renderer.Style
import dev.rustnative.renderer.Theme
import java.util.Locale
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AdaptiveLayoutTest {
    @Test
    fun rtlMirrorsTheRowAndTheNativeSliderGesture() = withActivity { activity ->
        activity.withFixture(Locale.US, 2f) {
            assertEquals(View.LAYOUT_DIRECTION_LTR, row.layoutDirection)
            assertTrue(label.right <= action.left)
            tapSliderOnPhysicalRight()
            val value = slider.value.toInt()
            assertTrue("LTR right-side tap selected $value", value in 60..95)
            assertEquals(listOf(Event.Select(5, value)), events)
        }
        activity.withFixture(ARABIC, 2f) {
            assertEquals(View.LAYOUT_DIRECTION_RTL, row.layoutDirection)
            assertEquals(View.LAYOUT_DIRECTION_RTL, slider.layoutDirection)
            assertTrue(action.right <= label.left)
            assertEquals(
                Layout.DIR_RIGHT_TO_LEFT,
                assertFullyLaidOut(label).getParagraphDirection(0),
            )
            assertEquals(ACTION_LABEL, action.contentDescription.toString())
            assertEquals(SLIDER_LABEL, slider.contentDescription.toString())
            assertTrue(action.width >= dp(48))
            assertTrue(action.height >= dp(48))
            tapSliderOnPhysicalRight()
            val value = slider.value.toInt()
            assertTrue("RTL right-side tap selected $value", value in 5..40)
            assertEquals(listOf(Event.Select(5, value)), events)
        }
    }

    @Test
    fun enlargedFontsWrapWithoutClippingAndSurviveAThemeUpdate() = withActivity { activity ->
        val (normalTextSize, normalHeight) =
            activity.withFixture(ARABIC, 1f) {
                assertFullyLaidOut(label)
                label.textSize to label.height
            }
        activity.withFixture(ARABIC, 2f) {
            val originalLabel = label
            assertTrue(label.textSize > normalTextSize)
            assertTrue(label.height > normalHeight)
            assertTrue(assertFullyLaidOut(label).lineCount > 1)
            assertTrue(slider.top >= row.bottom)

            updateTheme(20, 0xd0f0e0)
            assertSame(originalLabel, label)
            assertEquals(0xffd0f0e0.toInt(), label.currentTextColor)
            assertEquals(
                TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP,
                    20f,
                    label.resources.displayMetrics,
                ),
                label.textSize,
                0.01f,
            )
            assertFullyLaidOut(label)
            assertTrue(slider.top >= row.bottom)
            assertTrue(events.isEmpty())
        }
    }

    private fun withActivity(test: (MainActivity) -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { test(it) }
        }
    }

    private fun <T> MainActivity.withFixture(
        locale: Locale,
        fontScale: Float,
        test: Fixture.() -> T,
    ): T {
        val configuration =
            Configuration().apply {
                setLocale(locale)
                this.fontScale = fontScale
            }
        val context =
            ContextThemeWrapper(createConfigurationContext(configuration), R.style.AppTheme)
        assertEquals(fontScale, context.resources.configuration.fontScale, 0f)
        return Fixture(this, context).use { fixture ->
            fixture.mount()
            fixture.test()
        }
    }

    private class Fixture(private val activity: MainActivity, private val context: Context) :
        AutoCloseable {
        val events = mutableListOf<Event>()
        private val host =
            FrameLayout(context).apply {
                layoutDirection = resources.configuration.layoutDirection
            }
        private val renderer = NativeViews(activity, host, { events.add(it) }, { false })
        private val screen: ViewGroup
            get() = host.getChildAt(0) as ViewGroup

        val row: ViewGroup
            get() = screen.getChildAt(0) as ViewGroup

        val label: TextView
            get() = row.getChildAt(0) as TextView

        val action: ImageButton
            get() = row.getChildAt(1) as ImageButton

        val slider: Slider
            get() = screen.getChildAt(1) as Slider

        fun mount() {
            activity.addContentView(host, ViewGroup.LayoutParams(dp(320), dp(360)))
            renderer.apply(
                frame(
                    0,
                    Op.SetTheme(theme(16, 0xeef0f4)),
                    Op.CreateView(1, Kind.Screen),
                    Op.UpdateStyle(1, Style(padding = 12, gap = 8)),
                    Op.CreateView(2, Kind.Row),
                    Op.UpdateStyle(2, Style(gap = 8)),
                    Op.InsertChild(1, 2, 0),
                    Op.CreateView(3, Kind.Text),
                    Op.UpdateText(3, LONG_LABEL),
                    Op.UpdateStyle(3, Style(weight = 1)),
                    Op.InsertChild(2, 3, 0),
                    Op.CreateView(4, Kind.IconButton),
                    Op.SetLabel(4, ACTION_LABEL),
                    Op.UpdateProperties(4, listOf(Property.Icon("plus"))),
                    Op.InsertChild(2, 4, 1),
                    Op.CreateView(5, Kind.Slider),
                    Op.SetLabel(5, SLIDER_LABEL),
                    Op.UpdateProperties(5, listOf(Property.Value(50))),
                    Op.InsertChild(1, 5, 1),
                    Op.ReplaceScreen(1),
                )
            )
            layout()
        }

        fun updateTheme(size: Int, color: Int) {
            renderer.apply(frame(1, Op.SetTheme(theme(size, color))))
            layout()
        }

        fun tapSliderOnPhysicalRight() {
            val downTime = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event =
                    MotionEvent.obtain(
                        downTime,
                        SystemClock.uptimeMillis(),
                        action,
                        slider.width * 0.75f,
                        slider.height * 0.5f,
                        0,
                    )
                try {
                    assertTrue(slider.dispatchTouchEvent(event))
                } finally {
                    event.recycle()
                }
            }
        }

        fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

        private fun layout() {
            val width = dp(320)
            val height = dp(360)
            host.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            host.layout(0, 0, width, height)
        }

        override fun close() {
            renderer.clear()
            (host.parent as? ViewGroup)?.removeView(host)
        }
    }

    private companion object {
        val ARABIC: Locale = Locale.forLanguageTag("ar")
        const val LONG_LABEL = "عنوان طويل لاختبار التفاف النص في مساحة عرض صغيرة"
        const val ACTION_LABEL = "إضافة عنصر"
        const val SLIDER_LABEL = "مستوى الصوت"

        fun assertFullyLaidOut(label: TextView): Layout {
            val layout = requireNotNull(label.layout)
            assertTrue(layout.lineCount > 0)
            assertEquals(label.text.length, layout.getLineEnd(layout.lineCount - 1))
            for (line in 0 until layout.lineCount) {
                assertEquals(0, layout.getEllipsisCount(line))
            }
            assertTrue(
                layout.height <=
                    label.height - label.compoundPaddingTop - label.compoundPaddingBottom
            )
            return layout
        }

        fun frame(base: Int, vararg ops: Op) =
            Frame(1, base, base + 1, base + 1, false, byteArrayOf(), ops.toList())

        fun theme(size: Int, text: Int) =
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
    }
}
