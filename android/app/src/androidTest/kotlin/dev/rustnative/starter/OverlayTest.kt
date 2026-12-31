package dev.rustnative.starter

import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.rustnative.renderer.Event
import dev.rustnative.renderer.Frame
import dev.rustnative.renderer.Kind
import dev.rustnative.renderer.NativeViews
import dev.rustnative.renderer.Op
import dev.rustnative.renderer.Property
import org.hamcrest.Description
import org.hamcrest.Matchers.allOf
import org.hamcrest.TypeSafeMatcher
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OverlayTest {
    @Test
    fun dialogConfirmationEmitsOnce() =
        show(Kind.Dialog, Event.Tap(2)) {
            onView(withText("Confirm action")).perform(click())
        }

    @Test
    fun sheetBackDismissesOnce() =
        show(Kind.BottomSheet, Event.Dismiss(2)) {
            pressBack()
        }

    @Test
    fun snackbarActionEmitsOnce() =
        show(Kind.Snackbar, Event.Tap(2)) {
            val tap = click()
            val finishedSliding =
                object : TypeSafeMatcher<View>() {
                    override fun describeTo(description: Description) {
                        description.appendText(
                            "is at its resting position after the snackbar slide-in"
                        )
                    }

                    override fun matchesSafely(view: View): Boolean =
                        // Material translates the snackbar container, which carries the action.
                        generateSequence(view) { it.parent as? View }.all { it.translationY == 0f }
                }
            val action = allOf(withText("Confirm action"), tap.constraints, finishedSliding)
            awaitView(action)
            onView(action).perform(tap)
        }

    private fun show(kind: Kind, expected: Event, interact: () -> Unit) {
        val events = mutableListOf<Event>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var renderer: NativeViews
            scenario.onActivity { activity ->
                val host = FrameLayout(activity)
                activity.addContentView(host, FrameLayout.LayoutParams(-1, -1))
                renderer = NativeViews(activity, host, { events.add(it) }, { false })
                renderer.apply(
                    Frame(
                        1,
                        0,
                        1,
                        1,
                        false,
                        byteArrayOf(),
                        listOf(
                            Op.CreateView(1, Kind.Screen),
                            Op.CreateView(2, kind),
                            Op.UpdateText(2, "Test overlay"),
                            Op.UpdateProperties(
                                2,
                                listOf(Property.Options(listOf("Confirm action", "Cancel action"))),
                            ),
                            Op.InsertChild(1, 2, 0),
                            Op.ReplaceScreen(1),
                        ),
                    )
                )
            }
            awaitView(withText("Test overlay"))
            interact()
            scenario.onActivity {
                renderer.clear()
                assertEquals(listOf(expected), events)
            }
        }
    }
}
