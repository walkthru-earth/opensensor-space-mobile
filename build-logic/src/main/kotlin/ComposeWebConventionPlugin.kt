import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

/**
 * `opensensor.kmp.compose-web`, applied after `opensensor.kmp.compose-feature`. It adds the browser to
 * a shared UI module.
 *
 * A module asks for it, because a screen joins the web app only when a browser can really do what it
 * shows. The screens that pair, sync or keep files on the phone have no browser version, and a target
 * for all would need actuals for them that do nothing.
 *
 * - The `wasmJs` target of [openSensorWebTarget], compiled from the same `commonMain`.
 * - `src/uiTest/kotlin` holds the rendered Compose tests that the iOS simulator and the browser both
 *   run, with the helpers of `tools/ui-test`. A test in `iosTest` needs an iOS API, and one in `wasmJsTest` a browser API.
 * - `wasmJsBrowserTest` joins `verifyWeb`.
 */
@OptIn(ExperimentalWasmDsl::class)
class ComposeWebConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        check(pluginManager.hasPlugin("opensensor.kmp.compose-feature")) { "$path must apply opensensor.kmp.compose-feature first" }
        openSensorWebTarget()
        extensions.configure<KotlinMultiplatformExtension> {
            // Compose loads its Skia engine in a test only from a webpack bundle, which takes an executable.
            wasmJs { binaries.executable() }
            if (layout.projectDirectory.dir("src/uiTest").asFile.isDirectory) renderedTests()
        }
        addToGate(Gates.WEB, "wasmJsBrowserTest")
    }

    /** `src/uiTest/kotlin` with the helpers of `tools/ui-test`, compiled into the tests of each platform. */
    private fun Project.renderedTests() = extensions.configure<KotlinMultiplatformExtension> {
        val kit = rootProject.layout.projectDirectory.dir("tools/ui-test")
        for ((sourceSet, platform) in mapOf("iosTest" to "ios", "wasmJsTest" to "web")) {
            sourceSets.named { it == sourceSet }.configureEach {
                kotlin.srcDirs("src/uiTest/kotlin", kit.dir("shared"), kit.dir(platform))
            }
        }
        sourceSets.getByName("wasmJsTest").dependencies { implementation(catalogLibrary("compose-ui-test")) }
    }
}
