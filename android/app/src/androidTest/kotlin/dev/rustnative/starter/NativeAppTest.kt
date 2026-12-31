package dev.rustnative.starter

import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.accessibility.AccessibilityChecks
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.espresso.matcher.ViewMatchers.isChecked
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.not
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeAppTest {
    @Test
    fun themeAndNavigationSurviveRecreation() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            awaitView(withText("Settings"))
            onView(withText("Settings")).perform(click())
            awaitView(withText("Light"))
            onView(withText("Light")).perform(click())
            awaitView(allOf(withText("Light"), isChecked()))
            scenario.recreate()
            awaitView(allOf(withText("Light"), isChecked()))
            pressBack()
            awaitView(withText("Increase count"))
        }
        // A second ActivityScenario creates a new ViewModel, JNI worker and Rust session.
        ActivityScenario.launch(MainActivity::class.java).use {
            awaitView(withText("Settings"))
            onView(withText("Settings")).perform(click())
            awaitView(withText("Light"))
            val storage = "storage" in BuildConfig.MODULES.split(',')
            onView(withText("Light")).check(matches(if (storage) isChecked() else not(isChecked())))
            if (storage) {
                onView(withText("Light")).perform(click())
                awaitView(allOf(withText("Light"), not(isChecked())))
            }
        }
    }

    @Test
    fun counterAndInputSurviveRecreation() {
        AccessibilityChecks.enable()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            awaitView(withText("Increase count"))
            onView(withText("Increase count")).perform(click())
            awaitView(withContentDescription("Count: 1"))
            val field = isAssignableFrom(EditText::class.java)
            onView(field).perform(replaceText("Hello"))
            awaitView(allOf(withText("Hello"), not(field)))
            scenario.recreate()
            awaitView(withContentDescription("Count: 1"))
            onView(field).check(matches(withText("Hello")))
            onView(withText("1")).check(matches(isDisplayed()))
            if (BuildConfig.NETWORK) {
                onView(withText("Fill sample text")).perform(click())
                awaitView(allOf(withText("Rust"), not(field)))
                onView(field).check(matches(withText("Rust")))
            }
        }
    }
}
