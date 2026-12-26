import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.getByType
import org.jetbrains.compose.ComposeExtension
import org.jetbrains.compose.resources.ResourcesExtension
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

/**
 * `opensensor.web-app`. The web app, Kotlin/Wasm only, with the Compose setup of the phone apps.
 *
 * - The browser target of [openSensorWebTarget] and one script, `opensensor.js`, that loads the rest.
 * - No source maps. They would double the scripts, and the sources are public.
 * - Compose UI test with the helpers of `tools/ui-test` in `wasmJsTest`. `wasmJsBrowserTest` joins `verifyWeb`.
 */
@OptIn(ExperimentalWasmDsl::class)
class WebAppConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        applyOpenSensorCompose()
        openSensorWebTarget()
        extensions.configure<KotlinMultiplatformExtension> {
            compilerOptions { openSensorDefaults() }
            wasmJs {
                outputModuleName.set("opensensor")
                binaries.executable()
                browser {
                    commonWebpackConfig { outputFileName = "opensensor.js" }
                    webpackTask { sourceMaps = false }
                }
            }
            val kit = rootProject.layout.projectDirectory.dir("tools/ui-test")
            sourceSets.getByName("wasmJsTest") {
                kotlin.srcDirs(kit.dir("shared"), kit.dir("web"))
                dependencies {
                    implementation(catalogLibrary("kotlin-test"))
                    implementation(catalogLibrary("kotlinx-coroutines-test"))
                    implementation(catalogLibrary("compose-ui-test"))
                }
            }
        }
        extensions.getByType<ComposeExtension>().extensions.configure<ResourcesExtension> {
            publicResClass = false
            packageOfResClass = "${OpenSensorConventions.COMPOSE_NAMESPACE_ROOT}.${project.name}.resources"
            generateResClass = ResourcesExtension.ResourceClassGeneration.Always
        }
        addToGate(Gates.WEB, "wasmJsBrowserTest")
    }
}
