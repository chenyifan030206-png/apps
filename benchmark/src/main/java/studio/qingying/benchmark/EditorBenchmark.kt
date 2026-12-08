package studio.qingying.benchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test

private const val studio = "studio.qingying.raw.benchmark"
private const val timeout = 12_000L

private fun UiDevice.tapText(text: String) {
    checkNotNull(wait(Until.findObject(By.text(text)), timeout)) { "Missing control or imported fixture: $text" }.click()
}

private fun UiDevice.openPhoto() {
    val fixture = InstrumentationRegistry.getArguments().getString("qingyingPhoto")
        ?: error("Pass the display name of the imported benchmark photo via qingyingPhoto")
    checkNotNull(wait(Until.findObject(By.desc(fixture)), timeout)) { "Missing imported thumbnail: $fixture" }.click()
    tapText("编辑")
    tapText("光线")
}

private fun UiDevice.dragExposure() {
    val slider = checkNotNull(wait(Until.findObject(By.desc("曝光")), timeout)) { "Exposure slider unavailable" }
    val b = slider.visibleBounds
    val left = b.left + b.width() / 3
    val right = b.right - b.width() / 3
    repeat(5) {
        swipe(left, b.centerY(), right, b.centerY(), 44)
        swipe(right, b.centerY(), left, b.centerY(), 44)
    }
}

class EditorBenchmark {
    @get:Rule val benchmark = MacrobenchmarkRule()

    @Test fun coldLaunchWithoutProfile() = benchmark.measureRepeated(
        packageName = studio, metrics = listOf(StartupTimingMetric()),
        compilationMode = CompilationMode.None(), iterations = 5,
        setupBlock = { pressHome(); killProcess() }
    ) { startActivityAndWait() }

    @Test fun exposureWithoutProfile() {
        benchmark.measureRepeated(
            packageName = studio, metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.None(), iterations = 5,
            setupBlock = { killProcess(); startActivityAndWait(); device.openPhoto() }
        ) { device.dragExposure() }
    }

    @Test fun exposureWithProfile() {
        benchmark.measureRepeated(
            packageName = studio, metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.Partial(warmupIterations = 0), iterations = 5,
            setupBlock = { killProcess(); startActivityAndWait(); device.openPhoto() }
        ) { device.dragExposure() }
    }
}

class StudioBaselineProfile {
    @get:Rule val profile = BaselineProfileRule()

    @Test fun libraryAndEditor() = profile.collect(packageName = studio) {
        pressHome()
        startActivityAndWait()
        device.openPhoto()
        device.dragExposure()
    }
}
