package dev.rustnative.starter

import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.EditText
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.accessibility.AccessibilityChecks
import androidx.test.espresso.action.ViewActions.actionWithAssertions
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.espresso.matcher.ViewMatchers.isChecked
import androidx.test.espresso.matcher.ViewMatchers.isClickable
import androidx.test.espresso.matcher.ViewMatchers.isDescendantOfA
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isEnabled
import androidx.test.espresso.matcher.ViewMatchers.isSelected
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.tabs.TabLayout
import org.hamcrest.Matcher
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.startsWith
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeAppTest {
    @Before
    fun enableAccessibilityChecks() {
        assumeTrue("These journeys require the demonstration app", BuildConfig.DEMO)
        AccessibilityChecks.enable()
    }

    @After
    fun disableAccessibilityChecks() {
        AccessibilityChecks.disable()
    }

    @Test
    fun reselectingSettingsFromLicensesReturnsToSettingsRoot() {
        ActivityScenario.launch(MainActivity::class.java).use {
            openBottomDestination("Settings")
            scrollAndClick(button("About"))
            awaitView(button("Template license (Apache 2.0)"))
            scrollAndClick(button("Template license (Apache 2.0)"))
            awaitView(allOf(withText("Licenses"), isDisplayed()))
            val settings = allOf(bottomDestination("Settings"), isSelected())
            awaitView(settings)
            onView(settings).perform(selectDestination(accessibilityClick = true))
            awaitView(button("About"))
            onView(withText("Licenses")).check(doesNotExist())
        }
    }

    @Test
    fun counterSurvivesRecreationAndSystemBackFromAnotherTab() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val increase = withContentDescription("Increase count")
            awaitView(withContentDescription("Count: 0"))
            scrollAndClick(increase)
            awaitView(withContentDescription("Count: 1"))

            openBottomDestination("Components")
            awaitView(allOf(tab("Actions"), isSelected(), isDisplayed()))
            scenario.recreate()
            awaitView(allOf(tab("Actions"), isSelected(), isDisplayed()))
            pressBack()
            awaitView(allOf(bottomDestination("Home"), isSelected(), isDisplayed()))
            awaitView(withContentDescription("Count: 1"))

            scrollAndClick(withContentDescription("Reset count to 0"))
            awaitView(withContentDescription("Count: 0"))
        }
    }

    @Test
    fun themeSurvivesRecreationAndPersistsWhenStorageIsEnabled() {
        val dark = withText("Dark")
        val light = withText("Light")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openBottomDestination("Settings")
            scrollAndClick(light)
            awaitView(allOf(light, isChecked()))
            scenario.recreate()
            awaitView(allOf(light, isChecked(), isDisplayed()))
        }
        // A separate launch creates a new ViewModel, JNI worker and Rust session.
        ActivityScenario.launch(MainActivity::class.java).use {
            openBottomDestination("Settings")
            try {
                val storedTheme = if ("storage" in BuildConfig.MODULES.split(',')) light else dark
                awaitView(allOf(storedTheme, isChecked(), isDisplayed()))
            } finally {
                scrollAndClick(dark)
                awaitView(allOf(dark, isChecked()))
            }
        }
    }

    @Test
    fun inputFormValidatesRequiredAndLongLabelsThenSavesTrimmedText() {
        ActivityScenario.launch(MainActivity::class.java).use {
            openBottomDestination("Components")
            openTab("Inputs")
            awaitView(withText("Form inputs"))
            val save = button("Save entry")
            val editor = isAssignableFrom(EditText::class.java)
            val required = withText("Enter a value to continue.")
            val tooLong = withText("Use at most 32 characters.")
            scrollAndClick(save)
            awaitView(required)
            onView(required).perform(scrollTo()).check(matches(isDisplayed()))

            onView(editor).perform(scrollTo(), replaceText("a".repeat(33)), closeSoftKeyboard())
            awaitView(tooLong)
            onView(tooLong).perform(scrollTo()).check(matches(isDisplayed()))
            onView(required).check(doesNotExist())

            onView(editor).perform(scrollTo(), replaceText("  Field notes  "), closeSoftKeyboard())
            awaitView(withContentDescription("15 of 32 characters"))
            scrollAndClick(save)
            val saved = withText("Saved entry: Field notes")
            awaitView(saved)
            onView(saved).perform(scrollTo()).check(matches(isDisplayed()))
            onView(tooLong).check(doesNotExist())
        }
    }

    @Test
    fun settingsOpensAboutAndTheTemplateLicenseAndReturnsWithBack() {
        ActivityScenario.launch(MainActivity::class.java).use {
            openBottomDestination("Settings")
            scrollAndClick(button("About"))
            awaitView(withText("Active modules"))
            awaitView(withText("Licenses"))
            scrollAndClick(button("Template license (Apache 2.0)"))
            awaitView(allOf(withText("Template license (Apache 2.0)"), isDisplayed()))
            val terms = withText(containsString("TERMS AND CONDITIONS FOR USE"))
            awaitView(terms)
            onView(terms).check(matches(isDisplayed()))
            scrollAndClick(button("Next"))
            awaitView(allOf(withText(startsWith("2 / ")), isDisplayed()))

            pressBack()
            awaitView(button("Template license (Apache 2.0)"))
            val up = withContentDescription("Navigate up")
            awaitView(allOf(up, isDisplayed()))
            onView(up).perform(click())
            awaitView(button("About"))
            awaitView(allOf(bottomDestination("Settings"), isSelected()))
        }
    }

    @Test
    fun tenThousandRowsCanBeSearchedUpdatedFilteredAndRestored() {
        ActivityScenario.launch(MainActivity::class.java).use {
            openBottomDestination("Performance")
            val allRows = withText("Showing 10,000 of 10,000 rows")
            val oneRow = withText("Showing 1 of 10,000 rows")
            val list = isAssignableFrom(RecyclerView::class.java)
            val search = isAssignableFrom(EditText::class.java)
            awaitView(allRows)
            assertRowCount(list, 10_000)

            onView(search).perform(replaceText("9001"), closeSoftKeyboard())
            awaitView(oneRow)
            assertRowCount(list, 1)
            val original = listRow(list, "Row #9001", "Group 1 · Active")
            awaitView(allOf(original, isDisplayed()))
            onView(original).perform(click())
            awaitView(withText("Row #9001 set to Paused."))
            val updated = listRow(list, "Row #9001", "Group 1 · Paused")
            awaitView(allOf(updated, isDisplayed()))

            openTab("Paused")
            awaitView(allOf(tab("Paused"), isSelected()))
            onView(updated).check(matches(isDisplayed()))
            openTab("Archived")
            awaitView(withText("Showing 0 of 10,000 rows"))
            awaitView(withText("No matching rows"))
            onView(list).check(doesNotExist())
            scrollAndClick(button("Clear search and filters"))
            awaitView(allRows)
            awaitView(allOf(tab("All"), isSelected()))
            onView(search).check(matches(withText("")))
            assertRowCount(list, 10_000)
        }
    }

    @Test
    fun sampleSheetDecodesTheLocalFixtureAndFillsTheRealInput() {
        ActivityScenario.launch(MainActivity::class.java).use {
            openBottomDestination("Components")
            openTab("Feedback")
            scrollAndClick(button("Open sheet"))
            onView(withText("Fill sample text")).perform(click())
            awaitView(withText("Form inputs"))
            val editor = isAssignableFrom(EditText::class.java)
            awaitView(allOf(editor, withText("Rust")))
        }
    }

    @Test
    fun linkPolicyChecksSchemeAuthorityAndEncodedPathBeforeDispatch() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val address = "${context.packageName}://open/about/notices"
        fun open(uri: String, expected: Matcher<View>) {
            val intent =
                Intent(context, MainActivity::class.java)
                    .setAction(Intent.ACTION_VIEW)
                    .setData(Uri.parse(uri))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<MainActivity>(intent).use { awaitView(expected) }
        }
        val home = withContentDescription("Increase count")
        open(address, if (BuildConfig.LINKS) withText("Open-source licenses") else home)
        open("$address?extra=1", home)
        open(address.replace("open/", "open@other/"), home)
        open(address.replace("notices", "%6eotices"), home)
    }

    private fun openBottomDestination(label: String) {
        val destination = bottomDestination(label)
        awaitView(allOf(destination, isDisplayed()))
        onView(destination).perform(selectDestination())
    }

    // Material tabs have long-press tooltips. A slow emulator can stretch an
    // injected tap into a long press. Invoke the click without injecting touch.
    private fun selectDestination(accessibilityClick: Boolean = false) =
        actionWithAssertions(
            object : ViewAction {
                override fun getConstraints(): Matcher<View> =
                    allOf(isDisplayed(), isClickable(), isEnabled())

                override fun getDescription() = "Activate a visible navigation destination"

                override fun perform(ui: UiController, view: View) {
                    if (accessibilityClick) {
                        val click = AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK
                        val action =
                            view.createAccessibilityNodeInfo().actionList.single {
                                it.id == click.id || it.label == view.contentDescription
                            }
                        check(view.performAccessibilityAction(action.id, null))
                    } else {
                        check(view.performClick()) { "Navigation control rejected click" }
                    }
                    ui.loopMainThreadUntilIdle()
                }
            }
        )

    private fun openTab(label: String) {
        val target = tab(label)
        awaitView(allOf(target, isDisplayed()))
        onView(target).perform(selectDestination())
    }

    private fun bottomDestination(label: String): Matcher<View> =
        allOf(
            withContentDescription(label),
            isDescendantOfA(isAssignableFrom(BottomNavigationView::class.java)),
            isClickable(),
        )

    private fun tab(label: String): Matcher<View> =
        allOf(
            withContentDescription(label),
            isDescendantOfA(isAssignableFrom(TabLayout::class.java)),
            isClickable(),
        )

    private fun button(label: String): Matcher<View> =
        allOf(withText(label), isAssignableFrom(Button::class.java))

    private fun scrollAndClick(target: Matcher<View>) {
        awaitView(target)
        onView(target).perform(scrollTo(), click())
    }

    private fun listRow(list: Matcher<View>, title: String, subtitle: String): Matcher<View> =
        allOf(
            isDescendantOfA(list),
            isClickable(),
            hasDescendant(withText(title)),
            hasDescendant(withText(subtitle)),
        )

    private fun assertRowCount(list: Matcher<View>, expected: Int) {
        onView(list).check { view, error ->
            if (error != null) throw error
            assertEquals(expected, requireNotNull((view as RecyclerView).adapter).itemCount)
        }
    }
}
