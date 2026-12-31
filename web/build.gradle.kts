// The web app (docs/web.md). Discover, History, Files and Settings of the phone apps in a browser, built from the
// same shared modules. It connects no sensor.
import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest
import org.jetbrains.kotlin.gradle.targets.js.webpack.KotlinWebpack
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec

plugins {
    id("opensensor.web-app")
    alias(libs.plugins.aboutlibraries)
}

kotlin {
    sourceSets {
        wasmJsMain.dependencies {
            implementation(project(":feature:discover"))
            implementation(project(":feature:files"))
            implementation(project(":feature:history"))
            implementation(project(":feature:settings"))
            implementation(project(":feature:shell"))
            implementation(project(":ui:designsystem"))
            implementation(project(":ui:map"))
            implementation(project(":ui:strings"))
            // The recordings a person adds (WebArchive.kt).
            implementation(project(":core:archive"))
            implementation(project(":core:database"))
            implementation(project(":core:history"))
            implementation(project(":core:imports"))
            implementation(project(":core:sync"))
            implementation(project(":core:model"))
            implementation(project(":core:net"))
            implementation(project(":core:publicfeed"))
            implementation(project(":core:settings"))
            implementation(project(":core:storage"))
            implementation(project(":core:units"))
            // Without :family:registry, whose board kinds need the screens of a sensor.
            implementation(project(":family:air"))
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }
    }
}

tasks.withType<KotlinWebpack>().configureEach {
    inputs.dir(layout.projectDirectory.dir("webpack")).withPropertyName("webpackLoaders").withPathSensitivity(PathSensitivity.RELATIVE)
}

// start.js is tested as the page loads it, the file worker as the archive starts it, and the import with what real boards wrote.
val testFiles = tasks.register<Sync>("webTestFiles") {
    from(layout.projectDirectory.dir("src/wasmJsMain/resources"))
    from(rootProject.layout.projectDirectory.file("core/storage/worker/opfs-worker.js"))
    from(rootProject.layout.projectDirectory.dir("core/stac/src/commonTest/fixtures/stac-opensensor/spec/fixtures/golden")) { into("golden") }
    into(layout.buildDirectory.dir("webTestFiles"))
}
webTestFixtures(layout.buildDirectory.dir("webTestFiles").get())
tasks.withType<KotlinJsTest>().configureEach { dependsOn(testFiles) }

// Webpack packed it, so the site needs no copy.
tasks.named<Sync>("wasmJsBrowserDistribution") { exclude("sqlite-worker.mjs") }

// The version under Settings, About, and in the folder name of the build. Without one the build is a local one.
val givenVersion: Provider<String> = webVersionName()
val webVersion: Provider<String> = givenVersion.orElse("dev")
tasks.named<ProcessResources>("wasmJsProcessResources") {
    val version = webVersion
    inputs.property("webVersion", version)
    // The file worker of OpfsFiles.kt, as it is. It needs an address of its own, in the folder of the build.
    from(rootProject.layout.projectDirectory.file("core/storage/worker/opfs-worker.js"))
    // Kotlin does not copy the resources of a library, and webpack packs this one with SQLite.
    from(rootProject.layout.projectDirectory.file("core/database/src/wasmJsMain/resources/sqlite-worker.mjs"))
    filesMatching("index.html") { filter { it.replace("@VERSION@", version.get()) } }
}

// The library list under Settings, About, Third-party notices (build-logic LibraryNotices.kt), from the
// klibs the page links and the npm and C code of config/aboutlibraries-web/, which Gradle does not know.
val noticesConfig = tasks.register<Sync>("libraryNoticesConfig") {
    from(rootProject.layout.projectDirectory.dir("config/aboutlibraries"))
    from(rootProject.layout.projectDirectory.dir("config/aboutlibraries-web"))
    into(layout.buildDirectory.dir("aboutlibrariesConfig"))
}
val libraryDir = layout.buildDirectory.dir("generated/aboutLibraries/web")
configureLibraryNotices {
    collect.configPath.set(layout.buildDirectory.dir("aboutlibrariesConfig"))
    collect.all.set(true)
    collect.filterVariants.add("wasmJsRuntimeClasspath")
    export.outputFile.set(libraryDir.map { it.file("files/aboutlibraries.json") })
}
tasks.named("exportLibraryDefinitions") { dependsOn(noticesConfig) }
compose.resources {
    customDirectory("wasmJsMain", tasks.named("exportLibraryDefinitions").map { libraryDir.get() })
}
checkLibraryNotices(
    files(libraryDir.map { it.file("files/aboutlibraries.json") }).builtBy("exportLibraryDefinitions"),
    noticeArchives("wasmJsRuntimeClasspath", null),
    gate = "verifyWeb",
)

val tools: Directory = rootProject.layout.projectDirectory.dir("tools")

// The files a static server gets, each build in a folder of its own. OPENSENSOR_WEB_PREVIOUS is the folder of the site
// that is online, whose build stays (web-publish.yml).
val previousSite: Provider<String> = providers.environmentVariable("OPENSENSOR_WEB_PREVIOUS").filter { it.isNotBlank() }
val webSite = tasks.register<Exec>("webSite") {
    group = "build"
    description = "Lays the production files of the web app out for a static server"
    dependsOn("wasmJsBrowserDistribution")
    val files = layout.buildDirectory.dir("dist/wasmJs/productionExecutable")
    val site = layout.buildDirectory.dir("site")
    val script = tools.file("web_site.py")
    inputs.dir(files).withPropertyName("files").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(script).withPropertyName("script").withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(site)
    commandLine("python3", script.asFile, files.get().asFile, site.get().asFile)
    if (previousSite.isPresent) {
        inputs.dir(previousSite).withPropertyName("previous").withPathSensitivity(PathSensitivity.RELATIVE)
        args("--previous", previousSite.get())
    }
}

val checkWebBundle = tasks.register<Exec>("checkWebBundle") {
    group = "verification"
    description = "Fails when the site of the web app holds the demo sensor or public readings, misses a file or, with a version, is not fit to publish"
    val site = layout.buildDirectory.dir("site")
    inputs.files(webSite).withPropertyName("site").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(listOf("check_web_bundle.py", "web_site.py", "check_no_demo.py", "check_no_cells_feed.py").map(tools::file)).withPropertyName("tools").withPathSensitivity(PathSensitivity.RELATIVE)
    val report = layout.buildDirectory.file("reports/checkWebBundle.txt")
    outputs.file(report)
    commandLine("python3", tools.file("check_web_bundle.py").asFile, site.get().asFile, "--report", report.get().asFile)
    if (givenVersion.isPresent) args("--publish")
}

// The one check that opens the finished site. The browser tests of the module run without its files' layout.
val smokeWebSite = tasks.register<Exec>("smokeWebSite") {
    group = "verification"
    description = "Opens the site of the web app in headless Chrome, without internet"
    val node = rootProject.extensions.getByType<WasmNodeJsEnvSpec>()
    with(node) { dependsOn(rootProject.nodeJsSetupTaskProvider) }
    val site = layout.buildDirectory.dir("site")
    val script = tools.file("web_smoke.mjs")
    inputs.files(webSite).withPropertyName("site").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(script).withPropertyName("script").withPathSensitivity(PathSensitivity.RELATIVE)
    // The script opens this Chrome when it is set, so another one is another check.
    inputs.property("chrome", providers.environmentVariable("CHROME_BIN")).optional(true)
    val done = layout.buildDirectory.file("reports/smokeWebSite.txt")
    outputs.file(done)
    val nodePath = node.executable
    doFirst { (this as Exec).executable = nodePath.get() }
    args(script.asFile, site.get().asFile, done.get().asFile)
}

// The tests of a bench page that is no part of the site. They live here because this build has the Node and asks for Chrome.
val testBleBench = tasks.register<Exec>("testBleBench") {
    group = "verification"
    description = "Tests the Bluetooth bench page of tools/ against a fake board, in Node and in headless Chrome"
    val node = rootProject.extensions.getByType<WasmNodeJsEnvSpec>()
    with(node) { dependsOn(rootProject.nodeJsSetupTaskProvider) }
    val bench = tools.dir("ble-web-test")
    val tests = listOf("check", "page", "site").map { bench.file("test/$it.test.mjs").asFile }
    val nodePath = node.executable
    doFirst { (this as Exec).executable = nodePath.get() }
    args("--test")
    args(tests)
}
rootProject.tasks.named { it == "verifyWeb" }.configureEach { dependsOn(checkWebBundle, smokeWebSite, testBleBench) }
