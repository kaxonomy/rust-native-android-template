package dev.rustnative.macrobenchmark

import android.content.Intent
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PerformanceListBenchmark {
    @get:Rule val benchmark = MacrobenchmarkRule()

    @Test
    fun scrollPerformanceList() {
        measureList {
            val list = awaitElement(scrollingListWith(FIRST_ROW))
            list.setGestureMarginPercentage(0.1f)
            list.scroll(Direction.DOWN, 2f)
            check(device.wait(Until.gone(By.pkg(packageName).text(FIRST_ROW)), UI_TIMEOUT_MS)) {
                "The first row stayed visible after scrolling"
            }
            awaitElement(scrollingListWith(LATER_ROW))
        }
    }

    @Test
    fun updatePerformanceRow() {
        measureList {
            awaitElement(firstRowWithStatus(ACTIVE)).click()
            awaitElement(firstRowWithStatus(PAUSED))
        }
    }

    private fun measureList(measureBlock: MacrobenchmarkScope.() -> Unit) {
        assumeTrue("The Performance screen requires the demo", BuildConfig.DEMO)
        benchmark.measureRepeated(
            packageName = BuildConfig.TARGET_PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            iterations = ITERATIONS,
            setupBlock = {
                // A new task resets the demo's in-memory route, scroll position, and row edits.
                startActivityAndWait { it.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK) }
                awaitMountedScreen()
                awaitElement(By.pkg(packageName).clickable(true).desc(PERFORMANCE)).click()
                awaitElement(firstRowWithStatus(ACTIVE))
            },
            measureBlock = measureBlock,
        )
    }

    private fun MacrobenchmarkScope.scrollingListWith(rowTitle: Pattern): BySelector =
        By.pkg(packageName).scrollable(true).hasDescendant(By.text(rowTitle))

    private fun MacrobenchmarkScope.firstRowWithStatus(status: Pattern): BySelector =
        By.pkg(packageName).clickable(true).hasChild(By.text(FIRST_ROW)).hasChild(By.text(status))
}

private val PERFORMANCE = Pattern.compile("Performance|Rendimiento")
private val FIRST_ROW = Pattern.compile("(?:Row|Fila) #1")
private val LATER_ROW = Pattern.compile("(?:Row|Fila) #(?:[2-9]|[1-9][0-9]+)")
private val ACTIVE = Pattern.compile("Group 1 · Active|Grupo 1 · Activa")
private val PAUSED = Pattern.compile("Group 1 · Paused|Grupo 1 · En pausa")
