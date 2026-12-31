package dev.rustnative.starter

import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.textfield.TextInputLayout
import dev.rustnative.renderer.Body
import dev.rustnative.renderer.BridgeException
import dev.rustnative.renderer.Environment
import dev.rustnative.renderer.Event
import dev.rustnative.renderer.Frame
import dev.rustnative.renderer.Kind
import dev.rustnative.renderer.ListRow
import dev.rustnative.renderer.NativeBridge
import dev.rustnative.renderer.NativeViews
import dev.rustnative.renderer.Op
import dev.rustnative.renderer.Property
import dev.rustnative.renderer.Request
import dev.rustnative.renderer.Wire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RendererTest {
    @Test
    fun lifecycleAndBoundsOnARealJniWorker() {
        // AndroidJUnitRunner executes this method on its own non-UI thread.
        val directory =
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                .targetContext
                .filesDir
                .path
        val env =
            Environment("Test", directory, "en", false, false, false, "1", BuildConfig.MODULES, "")
        NativeBridge.load()
        try {
            fun exchange(epoch: Int, base: Int, serial: Int, body: Body) =
                Wire.decode(NativeBridge.exchange(Wire.encode(Request(epoch, base, serial, body))))
            val mount = Body.Mount(env, byteArrayOf())
            val first = exchange(1, 0, 1, mount)
            assertTrue(first.operations.any { it is Op.ReplaceScreen })
            val flags = Body.Batch(listOf(Event.Foreground(false), Event.Foreground(true)))
            for (i in 1..100) {
                assertEquals(i + 1, exchange(1, i, i + 1, flags).revision)
            }
            val stale = assertThrows(BridgeException::class.java) { exchange(1, 1, 2, flags) }
            assertEquals(3, stale.code)
            val large =
                assertThrows(BridgeException::class.java) {
                    Wire.decode(NativeBridge.exchange(ByteArray(Wire.MAX_REQUEST_BYTES + 1)))
                }
            assertEquals(5, large.code)
            val invalid =
                assertThrows(BridgeException::class.java) {
                    Wire.decode(NativeBridge.exchange(byteArrayOf(82, 78, 77, 0)))
                }
            assertEquals(2, invalid.code)
            NativeBridge.close()
            assertEquals(1, exchange(1, 0, 1, mount).revision)
        } finally {
            NativeBridge.close()
        }
    }

    @Test
    fun movesKeepIdentityAndOnlyVisibleRowsAreBound() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val host = FrameLayout(activity)
                activity.addContentView(host, ViewGroup.LayoutParams(900, 1700))
                val events = mutableListOf<Event>()
                val renderer = NativeViews(activity, host, { events.add(it) }, { false })
                renderer.apply(
                    frame(
                        0,
                        Op.CreateView(1, Kind.Screen),
                        Op.CreateView(2, Kind.Text),
                        Op.UpdateText(2, "First"),
                        Op.CreateView(3, Kind.Button),
                        Op.UpdateText(3, "Second"),
                        Op.CreateView(4, Kind.VirtualizedList),
                        Op.InsertChild(1, 2, 0),
                        Op.InsertChild(1, 3, 1),
                        Op.InsertChild(1, 4, 2),
                        Op.SpliceRows(
                            4,
                            0,
                            0,
                            List(10_000) { ListRow(it + 1, "Item ${it+1}", "") },
                        ),
                        Op.ReplaceScreen(1),
                    )
                )
                measure(host)
                val screen = host.getChildAt(0) as ViewGroup
                val label = screen.getChildAt(0) as TextView
                val button = screen.getChildAt(1)
                val list = screen.getChildAt(2) as RecyclerView
                assertEquals(10_000, list.adapter?.itemCount)
                assertTrue(list.childCount in 1..100)
                assertNotNull(list.findViewHolderForItemId(1))
                list.findViewHolderForItemId(1)?.itemView?.performClick()
                assertEquals(Event.Select(4, 1), events.single())
                renderer.apply(
                    frame(
                        1,
                        Op.MoveChild(1, 3, 0),
                        Op.UpdateText(2, "Updated"),
                        Op.UpdateProperties(3, listOf(Property.Enabled(false))),
                        Op.SpliceRows(4, 0, 1, listOf(ListRow(1, "Updated item", ""))),
                    )
                )
                measure(host)
                assertSame(button, screen.getChildAt(0))
                assertSame(label, screen.getChildAt(1))
                assertSame(list, screen.getChildAt(2))
                assertEquals("Updated", label.text.toString())
                assertEquals(false, button.isEnabled)
                assertEquals(1L, list.adapter?.getItemId(0))
                renderer.apply(frame(2, Op.RemoveChild(1, 4), Op.RemoveView(4)))
                assertNull(list.adapter)
                renderer.clear()
                assertEquals(0, host.childCount)
            }
        }
    }

    @Test
    fun nestedInputsFollowAncestorInteractivityAndKeepTheirOwnEnabledState() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val host = FrameLayout(activity)
                activity.addContentView(host, ViewGroup.LayoutParams(900, 1700))
                val events = mutableListOf<Event>()
                val renderer = NativeViews(activity, host, { events.add(it) }, { false })
                renderer.apply(
                    frame(
                        0,
                        Op.CreateView(1, Kind.Screen),
                        Op.CreateView(2, Kind.Column),
                        Op.CreateView(3, Kind.Column),
                        Op.CreateView(4, Kind.Checkbox),
                        Op.CreateView(5, Kind.TextField),
                        Op.CreateView(6, Kind.Checkbox),
                        Op.UpdateProperties(6, listOf(Property.Enabled(false))),
                        Op.InsertChild(1, 2, 0),
                        Op.InsertChild(2, 3, 0),
                        Op.InsertChild(3, 4, 0),
                        Op.InsertChild(3, 5, 1),
                        Op.InsertChild(3, 6, 2),
                        Op.ReplaceScreen(1),
                    )
                )
                val screen = host.getChildAt(0) as ViewGroup
                val parent = screen.getChildAt(0) as ViewGroup
                val inputs = parent.getChildAt(0) as ViewGroup
                val checkbox = inputs.getChildAt(0) as CompoundButton
                val editor = requireNotNull((inputs.getChildAt(1) as TextInputLayout).editText)
                val disabledCheckbox = inputs.getChildAt(2) as CompoundButton
                assertTrue(checkbox.isEnabled)
                assertTrue(editor.isEnabled)
                assertEquals(false, disabledCheckbox.isEnabled)

                fun assertBlocked(value: String) {
                    assertEquals(false, checkbox.isEnabled)
                    assertEquals(false, editor.isEnabled)
                    assertEquals(false, disabledCheckbox.isEnabled)
                    checkbox.isChecked = !checkbox.isChecked
                    editor.setText(value)
                    assertTrue(events.isEmpty())
                }

                renderer.apply(frame(1, Op.UpdateProperties(2, listOf(Property.Enabled(false)))))
                assertBlocked("Disabled")
                renderer.apply(
                    frame(
                        2,
                        Op.UpdateProperties(
                            2,
                            listOf(Property.Enabled(true), Property.Loading(true)),
                        ),
                    )
                )
                assertBlocked("Loading")
                renderer.apply(frame(3, Op.UpdateProperties(2, listOf(Property.Loading(false)))))
                assertTrue(checkbox.isEnabled)
                assertTrue(editor.isEnabled)
                assertEquals(false, disabledCheckbox.isEnabled)
                checkbox.performClick()
                editor.setText("Accepted")
                disabledCheckbox.isChecked = true
                assertEquals(listOf(Event.Toggle(4, true), Event.Edit(5, "Accepted")), events)
                renderer.clear()
            }
        }
    }

    private fun measure(host: View) {
        host.measure(
            View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1700, View.MeasureSpec.EXACTLY),
        )
        host.layout(0, 0, 900, 1700)
    }

    private fun frame(base: Int, vararg ops: Op) =
        Frame(1, base, base + 1, base + 1, false, byteArrayOf(), ops.toList())
}
