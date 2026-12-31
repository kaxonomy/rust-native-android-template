package dev.rustnative.starter

import android.os.SystemClock
import android.view.View
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.isRoot
import org.hamcrest.Matcher

/** The native worker is outside Espresso's main queue. Wait on an observable UI condition. */
internal fun awaitView(matcher: Matcher<View>) {
    onView(isRoot())
        .perform(
            object : ViewAction {
                override fun getConstraints() = isRoot()

                override fun getDescription() = "Wait for $matcher"

                override fun perform(ui: UiController, root: View) {
                    val end = SystemClock.elapsedRealtime() + 8_000L
                    val matchesView = hasDescendant(matcher)
                    while (!matchesView.matches(root)) {
                        check(SystemClock.elapsedRealtime() < end) {
                            "No View matched $matcher before timeout"
                        }
                        ui.loopMainThreadForAtLeast(16)
                    }
                }
            }
        )
}
