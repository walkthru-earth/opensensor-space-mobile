// The web app (docs/web.md). Discover and Settings of the phone apps in a browser, built from the same
// shared modules. It has no My devices, so it links no sensor, sync, archive or database module.
plugins {
    id("opensensor.web-app")
    alias(libs.plugins.aboutlibraries)
}

kotlin {
    sourceSets {
        wasmJsMain.dependencies {
            implementation(project(":feature:discover"))
            implementation(project(":feature:settings"))
            implementation(project(":feature:shell"))
            implementation(project(":ui:designsystem"))
            implementation(project(":ui:map"))
            implementation(project(":ui:strings"))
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

// The version under Settings, About, and the address that makes a browser take the script of a new build.
val webVersion: Provider<String> = providers.environmentVariable("OPENSENSOR_VERSION_NAME").filter { it.isNotBlank() }.orElse("dev")
tasks.named<ProcessResources>("wasmJsProcessResources") {
    val version = webVersion
    inputs.property("webVersion", version)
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

// The files a static server gets, without the demo sensor and public readings.
val checkWebBundle = tasks.register<Exec>("checkWebBundle") {
    group = "verification"
    description = "Fails when the production web bundle holds the demo sensor or public readings, or misses a file"
    dependsOn("wasmJsBrowserDistribution")
    val bundle = layout.buildDirectory.dir("dist/wasmJs/productionExecutable")
    val tools = rootProject.layout.projectDirectory.dir("tools")
    inputs.dir(bundle).withPropertyName("bundle").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(listOf("check_web_bundle.py", "check_no_demo.py", "check_no_cells_feed.py").map(tools::file)).withPropertyName("tools").withPathSensitivity(PathSensitivity.RELATIVE)
    val report = layout.buildDirectory.file("reports/checkWebBundle.txt")
    outputs.file(report)
    commandLine("python3", tools.file("check_web_bundle.py").asFile, bundle.get().asFile, "--report", report.get().asFile)
}
rootProject.tasks.named { it == "verifyWeb" }.configureEach { dependsOn(checkWebBundle) }
