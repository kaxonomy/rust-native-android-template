package dev.rustnative.macrobenchmark

import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.MemoryUsageMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StartupBenchmark {
    @get:Rule val benchmark = MacrobenchmarkRule()

    @Test fun coldStartup() = measureStartup(StartupMode.COLD)

    @Test fun warmStartup() = measureStartup(StartupMode.WARM)

    @OptIn(ExperimentalMetricApi::class)
    private fun measureStartup(mode: StartupMode) {
        benchmark.measureRepeated(
            packageName = BuildConfig.TARGET_PACKAGE,
            metrics =
                listOf(
                    StartupTimingMetric(),
                    MemoryUsageMetric(
                        MemoryUsageMetric.Mode.Max,
                        listOf(
                            MemoryUsageMetric.SubMetric.RssAnon,
                            MemoryUsageMetric.SubMetric.RssFile,
                        ),
                    ),
                ),
            startupMode = mode,
            iterations = ITERATIONS,
            setupBlock = { pressHome() },
        ) {
            startActivityAndWait()
            awaitMountedScreen()
        }
    }
}

internal fun MacrobenchmarkScope.awaitMountedScreen() {
    // Activity launch can finish before the Rust session mounts its first native screen.
    awaitElement(By.res(NATIVE_HOST).hasDescendant(By.pkg(packageName)))
}

internal fun MacrobenchmarkScope.awaitElement(selector: BySelector): UiObject2 =
    checkNotNull(device.wait(Until.findObject(selector), UI_TIMEOUT_MS)) {
        "Timed out waiting for $selector in $packageName"
    }

internal const val ITERATIONS = 10
internal const val UI_TIMEOUT_MS = 10_000L
private val NATIVE_HOST = Pattern.compile(".+:id/native_host")
