import org.gradle.api.Project
import org.gradle.api.file.Directory
import org.gradle.api.provider.Provider
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.targets.js.ir.KotlinJsIrLink
import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest
import org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenPlugin
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsPlugin
import org.jetbrains.kotlin.gradle.targets.wasm.yarn.WasmYarnPlugin
import org.jetbrains.kotlin.gradle.targets.wasm.yarn.WasmYarnRootEnvSpec

/** Karma settings and the fixture reader every module's browser tests share. */
private const val WEB_TEST_DIR = "tools/web-test"

/**
 * The browser target of a shared module, Kotlin/Wasm. Its tests run in headless Chrome through Karma,
 * which finds Chrome itself or reads its path from `CHROME_BIN`.
 *
 * Array reads and writes are range checked, as on the JVM and iOS. Without the flag a bad index is a
 * WebAssembly trap that no `catch` sees, and the Parquet reader answers a damaged file by catching it.
 * The flag counts where the final `.wasm` is linked, so a web app module needs it too.
 */
@OptIn(ExperimentalWasmDsl::class)
internal fun Project.openSensorWebTarget() {
    val karma = rootProject.layout.projectDirectory.dir("$WEB_TEST_DIR/karma.config.d")
    extensions.configure<KotlinMultiplatformExtension> {
        wasmJs {
            compilerOptions {
                freeCompilerArgs.add("-Xwasm-enable-array-range-checks")
                // The name of a private function holds the path of its file, and the web app ships it. Only a build
                // with a version drops this checkout from it, since the path in the options would keep two checkouts
                // from sharing the build cache.
                freeCompilerArgs.addAll(webVersionName().map { listOf("-Xklib-relative-path-base=${rootDir.path}") }.orElse(emptyList()))
            }
            browser {
                testTask {
                    useKarma {
                        useChromeHeadless()
                        useConfigDirectory(karma.asFile)
                    }
                    // The short form leaves out the message, and the place it names is a line of the packed script.
                    testLogging.exceptionFormat = TestExceptionFormat.FULL
                    inputs.dir(karma).withPropertyName("karmaConfig").withPathSensitivity(PathSensitivity.RELATIVE)
                }
            }
        }
    }
    linkOneWasmAtATime()
    useDeclaredWebToolRepositories()
}

/** The version of a web build that is to go online. Absent for a local one. */
fun Project.webVersionName(): Provider<String> = providers.environmentVariable("OPENSENSOR_VERSION_NAME").filter { it.isNotBlank() }

/** Holds no state. Gradle counts who uses it, see [linkOneWasmAtATime]. */
internal abstract class WasmLinks : BuildService<BuildServiceParameters.None>

/**
 * A link compiles the whole program, Compose included, so a UI module needs a large part of the Kotlin
 * daemon's heap for it. All links share that one daemon, and several at once run it out of memory.
 */
private fun Project.linkOneWasmAtATime() {
    val links = gradle.sharedServices.registerIfAbsent("wasmLinks", WasmLinks::class.java) { maxParallelUsages.set(1) }
    tasks.withType<KotlinJsIrLink>().configureEach { usesService(links) }
}

/**
 * Node, Yarn and Binaryen come from the repositories `settings.gradle.kts` declares. A null base URL
 * stops the Kotlin plugin from adding its own to a project, which `FAIL_ON_PROJECT_REPOS` refuses.
 */
private fun Project.useDeclaredWebToolRepositories() {
    for (p in setOf(this, rootProject)) {
        p.plugins.withType<WasmNodeJsPlugin> { p.extensions.configure<WasmNodeJsEnvSpec> { downloadBaseUrl.set(null as String?) } }
        p.plugins.withType<BinaryenPlugin> { p.extensions.configure<BinaryenEnvSpec> { downloadBaseUrl.set(null as String?) } }
        p.plugins.withType<WasmYarnPlugin> { p.extensions.configure<WasmYarnRootEnvSpec> { downloadBaseUrl.set(null as String?) } }
    }
}

/**
 * Lets the browser tests of this module read the files under [dir] with `webFixtureBytes(path)`. A
 * browser has no file system, so Karma serves the folder from this checkout.
 */
fun Project.webTestFixtures(dir: Directory) {
    extensions.configure<KotlinMultiplatformExtension> {
        sourceSets.getByName("wasmJsTest").kotlin.srcDir(rootProject.layout.projectDirectory.dir("$WEB_TEST_DIR/kotlin"))
    }
    tasks.withType<KotlinJsTest>().configureEach {
        environment("OPENSENSOR_WEB_FIXTURES", dir.asFile.absolutePath)
        inputs.dir(dir).withPropertyName("webFixtures").withPathSensitivity(PathSensitivity.RELATIVE)
    }
}
