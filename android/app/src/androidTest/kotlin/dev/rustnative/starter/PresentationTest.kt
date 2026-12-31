package dev.rustnative.starter

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.textfield.TextInputLayout
import dev.rustnative.renderer.Event
import dev.rustnative.renderer.Frame
import dev.rustnative.renderer.Kind
import dev.rustnative.renderer.ListRow
import dev.rustnative.renderer.NativeViews
import dev.rustnative.renderer.Op
import dev.rustnative.renderer.Style
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PresentationTest {
    @Test
    fun remountRestoresScrollAfterLayoutAndFindsTheSameRowByKey() = withHost { activity, host ->
        val rows = List(40) { ListRow(it + 1, "Row ${it + 1}", "") }
        val original = NativeViews(activity, host, {}, { false })
        original.apply(scrollFrame(rows))
        layout(host)

        val oldRoot = root(host)
        val oldScroll = oldRoot.getChildAt(0) as ScrollView
        val oldList = oldRoot.getChildAt(1) as RecyclerView
        oldScroll.scrollTo(0, 162)
        manager(oldList).scrollToPositionWithOffset(10, -23)
        layout(host)
        assertEquals(162, oldScroll.scrollY)
        assertEquals(11L to -23, listAnchor(oldList))

        val saved = original.savePresentation()
        original.clear()
        val replacement = NativeViews(activity, host, {}, { false })
        val prepended = List(5) { ListRow(100 + it, "New row ${it + 1}", "") } + rows
        replacement.apply(scrollFrame(prepended))
        replacement.restorePresentation(saved)
        replacement.restorePresentation(saved)
        val pending = replacement.savePresentation()
        replacement.apply(scrollFrame(prepended))
        replacement.restorePresentation(pending)

        layout(host)
        val newRoot = root(host)
        val newScroll = newRoot.getChildAt(0) as ScrollView
        val newList = newRoot.getChildAt(1) as RecyclerView
        assertNotSame(oldScroll, newScroll)
        assertEquals(162, newScroll.scrollY)
        assertEquals(15, manager(newList).findFirstVisibleItemPosition())
        assertEquals(11L to -23, listAnchor(newList))

        replacement.apply(scrollFrame(prepended, rootId = 10))
        replacement.restorePresentation(saved)
        layout(host)
        assertEquals(0, (root(host).getChildAt(0) as ScrollView).scrollY)
        replacement.clear()
    }

    @Test
    fun remountRestoresEditorFocusAndClampsSelectionToTheNewText() = withHost { activity, host ->
        val events = mutableListOf<Event>()
        val original = NativeViews(activity, host, { events.add(it) }, { false })
        original.apply(editorFrame(Kind.TextField, "Original value"))
        layout(host)

        val oldEditor = editor(host)
        assertTrue(oldEditor.requestFocus())
        oldEditor.setSelection(2, 8)
        val saved = original.savePresentation()
        original.clear()

        val replacement = NativeViews(activity, host, { events.add(it) }, { false })
        replacement.apply(editorFrame(Kind.TextField, "Short"))
        replacement.restorePresentation(saved)
        layout(host)

        val newEditor = editor(host)
        assertNotSame(oldEditor, newEditor)
        assertTrue(newEditor.isFocused)
        assertEquals(2, newEditor.selectionStart)
        assertEquals(5, newEditor.selectionEnd)
        assertEquals("Short", newEditor.text.toString())
        assertTrue(events.isEmpty())

        replacement.apply(editorFrame(Kind.PasswordField, "Fixture password"))
        layout(host)
        val password = editor(host)
        assertTrue(password.requestFocus())
        password.setSelection(1, 5)
        assertFalse(replacement.savePresentation().containsKey("editor"))
        replacement.clear()
    }

    @Test
    fun returningToScrollRouteRestoresOffsetUnlessTheFrameRequestsAnother() =
        withHost { activity, host ->
            val renderer = NativeViews(activity, host, {}, { false })
            val scrollPage =
                listOf(
                    Op.CreateView(2, Kind.ScrollView),
                    Op.UpdateStyle(2, Style(height = 320)),
                    Op.CreateView(3, Kind.Spacer),
                    Op.UpdateStyle(3, Style(height = 1000)),
                    Op.InsertChild(2, 3, 0),
                    Op.InsertChild(1, 2, 0),
                )
            val removeScroll =
                listOf(
                    Op.RemoveChild(2, 3),
                    Op.RemoveView(3),
                    Op.RemoveChild(1, 2),
                    Op.RemoveView(2),
                )

            renderer.apply(mountRoute(scrollPage))
            layout(host)
            val screen = root(host)
            val oldScroll = screen.getChildAt(0) as ScrollView
            oldScroll.scrollTo(0, 162)
            assertEquals(162, oldScroll.scrollY)

            renderer.apply(frame(1, removeScroll + anotherPage))
            renderer.apply(frame(2, removeAnotherPage + scrollPage))
            layout(host)
            val returned = root(host).getChildAt(0) as ScrollView
            assertNotSame(oldScroll, returned)
            assertEquals(162, returned.scrollY)

            renderer.apply(frame(3, removeScroll + anotherPage))
            renderer.apply(frame(4, removeAnotherPage + scrollPage + Op.ScrollTo(2, 77)))
            layout(host)
            assertEquals(77, (root(host).getChildAt(0) as ScrollView).scrollY)

            val differentKind = listOf(Op.CreateView(2, Kind.Column), Op.InsertChild(1, 2, 0))
            renderer.apply(frame(5, removeScroll + differentKind))
            renderer.apply(frame(6, listOf(Op.RemoveChild(1, 2), Op.RemoveView(2)) + scrollPage))
            layout(host)
            assertEquals(0, (root(host).getChildAt(0) as ScrollView).scrollY)
            renderer.clear()
        }

    @Test
    fun returningToListRouteRestoresAnchorByKeyAfterRowsMove() = withHost { activity, host ->
        val renderer = NativeViews(activity, host, {}, { false })
        val rows = List(40) { ListRow(it + 1, "Row ${it + 1}", "") }
        renderer.apply(mountRoute(listRoute(rows)))
        layout(host)

        val oldList = routeList(host)
        manager(oldList).scrollToPositionWithOffset(10, -23)
        layout(host)
        assertEquals(11L to -23, listAnchor(oldList))

        val removeList =
            listOf(Op.RemoveChild(2, 5), Op.RemoveView(5), Op.RemoveChild(1, 2), Op.RemoveView(2))
        renderer.apply(frame(1, removeList + anotherPage))
        val prepended = List(5) { ListRow(100 + it, "New row ${it + 1}", "") } + rows
        renderer.apply(frame(2, removeAnotherPage + listRoute(prepended)))
        layout(host)

        val returned = routeList(host)
        assertNotSame(oldList, returned)
        assertEquals(15, manager(returned).findFirstVisibleItemPosition())
        assertEquals(11L to -23, listAnchor(returned))
        renderer.clear()
    }

    private val anotherPage =
        listOf(
            Op.CreateView(9, Kind.Text),
            Op.UpdateText(9, "Another route"),
            Op.InsertChild(1, 9, 0),
        )

    private val removeAnotherPage = listOf(Op.RemoveChild(1, 9), Op.RemoveView(9))

    private fun withHost(test: (MainActivity, FrameLayout) -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val host = FrameLayout(activity)
                activity.addContentView(host, ViewGroup.LayoutParams(WIDTH, HEIGHT))
                test(activity, host)
            }
        }
    }

    private fun layout(host: View) {
        host.measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY),
        )
        host.layout(0, 0, WIDTH, HEIGHT)
    }

    private fun root(host: FrameLayout): ViewGroup = host.getChildAt(0) as ViewGroup

    private fun editor(host: FrameLayout): EditText =
        requireNotNull((root(host).getChildAt(0) as TextInputLayout).editText)

    private fun manager(list: RecyclerView): LinearLayoutManager =
        list.layoutManager as LinearLayoutManager

    private fun listAnchor(list: RecyclerView): Pair<Long, Int> {
        val layout = manager(list)
        val child = requireNotNull(layout.findViewByPosition(layout.findFirstVisibleItemPosition()))
        return list.getChildItemId(child) to (layout.getDecoratedTop(child) - list.paddingTop)
    }

    private fun routeList(host: FrameLayout): RecyclerView =
        (root(host).getChildAt(0) as ViewGroup).getChildAt(0) as RecyclerView

    private fun listRoute(rows: List<ListRow>): List<Op> =
        listOf(
            Op.CreateView(2, Kind.Column),
            Op.UpdateStyle(2, Style(weight = 1)),
            Op.CreateView(5, Kind.VirtualizedList),
            Op.UpdateStyle(5, Style(weight = 1)),
            Op.InsertChild(2, 5, 0),
            Op.InsertChild(1, 2, 0),
            Op.SpliceRows(5, 0, 0, rows),
        )

    private fun mountRoute(route: List<Op>) =
        frame(0, listOf(Op.CreateView(1, Kind.Screen)) + route + Op.ReplaceScreen(1))

    private fun scrollFrame(rows: List<ListRow>, rootId: Int = 1) =
        mount(
            Op.CreateView(rootId, Kind.Screen),
            Op.CreateView(2, Kind.ScrollView),
            Op.CreateView(3, Kind.Column),
            Op.CreateView(4, Kind.Spacer),
            Op.UpdateStyle(4, Style(height = 1000)),
            Op.CreateView(5, Kind.VirtualizedList),
            Op.InsertChild(3, 4, 0),
            Op.InsertChild(2, 3, 0),
            Op.InsertChild(rootId, 2, 0),
            Op.InsertChild(rootId, 5, 1),
            Op.SpliceRows(5, 0, 0, rows),
            Op.ReplaceScreen(rootId),
        )

    private fun editorFrame(kind: Kind, text: String) =
        mount(
            Op.CreateView(1, Kind.Screen),
            Op.CreateView(2, kind),
            Op.UpdateText(2, text),
            Op.InsertChild(1, 2, 0),
            Op.ReplaceScreen(1),
        )

    private fun mount(vararg operations: Op) = frame(0, operations.toList())

    private fun frame(base: Int, operations: List<Op>) =
        Frame(1, base, base + 1, base + 1, false, byteArrayOf(), operations)

    private companion object {
        const val WIDTH = 900
        const val HEIGHT = 1200
    }
}
