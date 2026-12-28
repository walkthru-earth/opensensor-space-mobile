plugins {
    // AGP with the shared SDK levels and bytecode 17 (build-logic OpenSensorConventions).
    id("opensensor.android.application")
    alias(libs.plugins.hilt.gradle)
    alias(libs.plugins.ksp)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.aboutlibraries)
}

// The library list under Settings, About and help, Third-party notices. Each variant's list is generated
// into its resources as R.raw.aboutlibraries (build-logic LibraryNotices.kt), and
// checkLibraryNotices in `verify` fails for a shipped library without a licence or its notices.
configureLibraryNotices()
checkLibraryNotices(
    listOf("debug", "release").map { variant ->
        files(layout.buildDirectory.file("generated/aboutLibraries/$variant/res/raw/aboutlibraries.json"))
            .builtBy("prepareLibraryDefinitions${variant.replaceFirstChar(Char::uppercase)}")
    },
    // The release AARs and jars of the index.txt lines with from= folders, to compare notices.
    noticeArchives("releaseRuntimeClasspath", "aar", "jar"),
    gate = "verify",
)

// Google Play takes an app bundle, so building one needs the published privacy policy address. The
// rolling APK does not. release.yml runs the check itself for a `v*` tag, whose APK a store can take
// (docs/store-compliance.md).
val checkStorePrivacyPolicy = registerStorePrivacyPolicyCheck()
tasks.matching { it.name == "packageReleaseBundle" }.configureEach { dependsOn(checkStorePrivacyPolicy) }

// CI (.github/workflows/release.yml) stamps the build through the environment; a local build keeps
// the defaults. Read through providers so the configuration cache stays valid. A variable that is
// set but blank (GitHub exports an unset secret as "") counts as absent.
fun env(name: String): String? = providers.environmentVariable(name).orNull?.takeIf { it.isNotBlank() }
val ciVersionCode = env("OPENSENSOR_VERSION_CODE")?.toIntOrNull()
val ciVersionName = env("OPENSENSOR_VERSION_NAME")
val releaseSigningVariables = listOf(
    "OPENSENSOR_KEYSTORE_FILE",
    "OPENSENSOR_KEYSTORE_PASSWORD",
    "OPENSENSOR_KEY_ALIAS",
    "OPENSENSOR_KEY_PASSWORD",
)
val requestedReleaseTasks = gradle.startParameter.taskNames.any { task ->
    task.substringAfterLast(':').contains("release", ignoreCase = true)
}
val missingReleaseSigningVariables = releaseSigningVariables.filter { env(it) == null }

// Local R8 check without the project key. `-Popensensor.localRelease=true` signs the minified release
// with the debug key so `./gradlew :app:assembleRelease -Popensensor.localRelease=true` works on any
// machine. Such an APK cannot update a release install and must never be published, so the flag is
// refused on CI (GitHub Actions sets CI=true) and the release workflow never passes it.
val localRelease = providers.gradleProperty("opensensor.localRelease").orNull == "true"
if (localRelease && env("CI") != null) {
    throw GradleException("opensensor.localRelease is a local check only and is refused on CI")
}
if (requestedReleaseTasks && !localRelease && missingReleaseSigningVariables.isNotEmpty()) {
    throw GradleException(
        "Release tasks require project signing credentials; missing: ${missingReleaseSigningVariables.joinToString()}" +
            " (for a local minified build without them pass -Popensensor.localRelease=true)",
    )
}
val releaseKeystore = env("OPENSENSOR_KEYSTORE_FILE")?.let { rootProject.file(it) }
if (requestedReleaseTasks && !localRelease && releaseKeystore?.isFile != true) {
    throw GradleException("OPENSENSOR_KEYSTORE_FILE must name an existing regular file")
}

android {
    namespace = "space.opensensor.app"

    defaultConfig {
        applicationId = "space.opensensor.app"
        versionCode = ciVersionCode ?: 1
        versionName = ciVersionName ?: "1.0"
        manifestPlaceholders["appLabel"] = "@string/app_name"

        // The ABIs every native library ships for. x86 and x86_64 lack h3, so they are not packaged (#61).
        // tools/check_apk_abis.py fails CI when the APK carries any other set.
        ndk {
            // ChromeOS runs these ARM builds through its binary translator.
            //noinspection ChromeOsAbiSupport
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    signingConfigs {
        if (!localRelease && releaseKeystore != null && missingReleaseSigningVariables.isEmpty()) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = env("OPENSENSOR_KEYSTORE_PASSWORD")
                keyAlias = env("OPENSENSOR_KEY_ALIAS")
                keyPassword = env("OPENSENSOR_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        getByName("release") {
            // Not for merging. The build for the first real upload stands beside the installed app, with its own
            // id, name and data, so the installed one keeps its files. Only the local flag gives it, which CI refuses.
            if (localRelease) {
                applicationIdSuffix = ".hostedtest"
                manifestPlaceholders["appLabel"] = "OS upload test"
            }
            // AGP 9.3+ DSL: R8 code optimization and resource shrinking together, with the default
            // Android rules (proguard-android-optimize). Project rules live in src/main/keepRules/*.keep.
            // https://developer.android.com/topic/performance/app-optimization/enable-app-optimization
            optimization {
                enable = true
            }
            signingConfig = if (localRelease) {
                signingConfigs.getByName("debug")
            } else {
                signingConfigs.findByName("release")
            }
        }
    }

    // Only the languages of the app. AndroidX brings its own words in 80 more, and with those in the APK
    // Android answers a French then Arabic phone in French, which this app shows in English.
    androidResources {
        localeFilters += listOf("en", "ar")
    }

    // Every language ships in the base APK. The per-app language picker and AppLanguage (which moves
    // the resolved language to the front) then never meet a language whose resources Play left out.
    bundle {
        language {
            enableSplit = false
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // com.uber:h3 ships its JNI library for every OS as jar resources. Android cannot load
            // a library from a jar, so ExtractH3Jni below copies the Android ones into jniLibs and
            // the jar copies stay out of the APK.
            excludes += setOf("/darwin-*/**", "/linux-*/**", "/windows-*/**", "/freebsd-*/**", "/android-*/**")
        }
    }

    testOptions {
        // Lets JVM tests exercise classes that call android.util.Log (TcpLinkDriver loopback test).
        unitTests.isReturnDefaultValues = true
        // The app resources for AppLanguageChoiceTest.
        unitTests.isIncludeAndroidResources = true
    }

    lint {
        // Offline-first: fail the build on lint errors so an insecure API or a
        // permission nobody reviewed cannot slip in unnoticed. INTERNET is declared
        // deliberately for the mDNS-discovered LAN transport and the anonymous public GETs (see the manifest).
        // Existing warnings are recorded in lint-baseline.xml; any new warning fails the build.
        // Regenerate only after review: ./gradlew :app:updateLintBaseline
        abortOnError = true
        warningsAsErrors = true
        checkDependencies = false
        baseline = file("lint-baseline.xml")
        // Version notices change whenever an upstream library ships, not when this code changes.
        // Dependabot (.github/dependabot.yml) owns updates, so these checks would only make the
        // gate fail on a date.
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
    }
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
        )
    }
}

composeCompiler {
    // Strong skipping and intrinsic remember are on by default in this Kotlin
    // (the explicit flag is deprecated and slated for removal in 2.5.0).
    reportsDestination = layout.buildDirectory.dir("compose_compiler")
}

/**
 * Copies the Android builds of the H3 JNI library out of the `com.uber:h3` jar into a jniLibs
 * directory (`arm64-v8a`, `armeabi-v7a`), where `System.loadLibrary("h3-java")` finds them.
 * The jar has no x86_64 build, so x86_64 devices show the Discover empty state.
 */
abstract class ExtractH3Jni : DefaultTask() {
    @get:InputFiles
    abstract val jar: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @get:Inject
    abstract val files: FileSystemOperations

    @get:Inject
    abstract val archives: ArchiveOperations

    @TaskAction
    fun extract() {
        val abis = mapOf("android-arm64" to "arm64-v8a", "android-arm" to "armeabi-v7a")
        files.sync {
            into(output)
            jar.forEach { file ->
                abis.forEach { (from, abi) ->
                    from(archives.zipTree(file)) {
                        include("$from/libh3-java.so")
                        eachFile { path = "$abi/$name" }
                        includeEmptyDirs = false
                    }
                }
            }
        }
    }
}

val h3Natives: Configuration by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}
val extractH3Jni = tasks.register<ExtractH3Jni>("extractH3Jni") {
    jar.from(h3Natives)
    output.set(layout.buildDirectory.dir("generated/h3Jni"))
}
androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(extractH3Jni, ExtractH3Jni::output)
        // ManifestPermissionsTest reads the variant's merged manifest, with every library manifest
        // folded in. As a task input it builds first, and any manifest change reruns the test.
        val mergedManifest = variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST)
        val unitTest = "test${variant.name.replaceFirstChar { it.uppercase() }}UnitTest"
        tasks.withType<Test>().matching { it.name == unitTest }.configureEach {
            inputs.file(mergedManifest).withPropertyName("mergedManifest").withPathSensitivity(PathSensitivity.NONE)
            jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Dopensensor.mergedManifest=${mergedManifest.get().asFile.absolutePath}") })
        }
    }
}

android.sourceSets.getByName("test") {
    // The Parquet fixtures (real device files + PyArrow expectations) live once, in :core:parquet.
    resources.srcDir(rootProject.file("core/parquet/src/test/resources"))
    // The device fixtures predate the `opensensor` footer. This moves their old keys into one.
    kotlin.srcDir(rootProject.file("core/history/src/legacyFooterFixtures/kotlin"))
}

dependencies {
    // Pure modules: contract mirror, file format, analysis. Nothing Android below :app.
    implementation(project(":core:protocol"))
    // Board templates, the metric registry and the bundled catalog.
    implementation(project(":core:model"))
    implementation(project(":core:parquet"))
    implementation(project(":core:history"))
    // The WHO scales and moods of the air family.
    implementation(project(":family:air"))
    // The sensor families and Thing kinds the app installs at launch (data/di/ThingModule).
    implementation(project(":family:registry"))
    // Request session, sync policies, planner and progress maths, shared with iOS.
    implementation(project(":core:sync"))
    // Board templates the device serves or a file footer links to (BoardDescriptors, TemplateHrefs).
    implementation(project(":core:templates"))
    // The demo sensor, debug builds and host tests only. The release classpath must not hold it
    // (checkNoDemoShipped, #310).
    debugImplementation(project(":core:demo"))
    testImplementation(project(":core:demo"))
    // Android resources and LocaleList on the host (AppLanguageChoiceTest).
    testImplementation(libs.robolectric)
    implementation(project(":core:storage"))
    // The ThingKinds registry and the PublishGate in front of FileItems.
    implementation(project(":core:thing"))
    // The Discover map (shared Compose with iOS) and the public feed port behind it.
    implementation(project(":feature:discover"))
    implementation(project(":feature:history"))
    // The Today screen, shared Compose with iOS. The ViewModel adapts the repository to its port.
    implementation(project(":feature:today"))
    implementation(project(":ui:designsystem"))
    // The shared copy catalogue. Device messages are worded there once for both phones.
    implementation(project(":ui:strings"))
    // The shared map. The app sizes and clears its tile cache (MapCache).
    implementation(project(":ui:map"))
    // The shared permission policy. The Android launchers stay in ui/permissions/RuntimeAccess.kt.
    implementation(project(":ui:permissions"))
    implementation(project(":core:publicfeed"))
    implementation(project(":core:units"))
    // App preferences on the shared DataStore, same file and keys as before (data/settings).
    implementation(project(":core:settings"))
    // The Settings screen, shared Compose with iOS.
    implementation(project(":feature:settings"))
    implementation(project(":feature:devices"))
    // The Device section (pairing, Wi-Fi, Sync over Wi-Fi, bonds, sticker), shared Compose with iOS.
    implementation(project(":feature:device"))
    // The Add sensor wizard, shared Compose with iOS.
    implementation(project(":feature:setup"))
    // The Files screen, the file inspector and the shared export (docs/screens.md, Files).
    implementation(project(":feature:files"))
    // The Debug screen, shared Compose with iOS.
    implementation(project(":feature:debug"))
    h3Natives(libs.h3)

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)

    // Core Android dependencies
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)

    // Hilt Dependency Injection
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    // Lets Hilt read Kotlin 2.5 metadata, see kotlin-metadata-jvm in libs.versions.toml. A constraint,
    // so it only raises the version Dagger already pulls in and adds nothing of its own.
    constraints {
        ksp(libs.kotlin.metadata.jvm) { because("Dagger 2.61 ships kotlin-metadata-jvm 2.3.21, google/dagger#5415") }
    }

    // Arch Components
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // The shared Room database (entities, DAOs, migrations, schema), opened on the bundled driver.
    implementation(project(":core:database"))

    // Compose
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    // Tooling
    debugImplementation(libs.androidx.compose.ui.tooling)

    // Local tests: jUnit, coroutines, Android runner
    testImplementation(project(":core:storage:testkit"))
    testImplementation(project(":core:net:testkit"))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.androidx.sqlite.bundled.jvm)

    // Navigation. The shared shell brings Navigation 3 UI and the ViewModel entry decorator, which
    // resolve on Android to the androidx artifacts (docs/adr/0001-shared-navigation.md).
    implementation(project(":feature:shell"))
    implementation(libs.androidx.navigation3.runtime)

    // Coroutines on Android
    implementation(libs.kotlinx.coroutines.android)

    // System-hosted barcode UI; no app camera permission. Manual entry remains available offline.
    implementation(libs.google.code.scanner)

    // Preferences (Advanced mode switch)
    implementation(libs.androidx.datastore.preferences)

    // Auto-sync: WorkManager periodic/expedited worker with a Hilt-injected factory
    implementation(libs.androidx.work.runtime.ktx)
    // WorkManager's own database stays on the Room 2 that the published builds ran. Alone it asks for an
    // older one, made for a much older androidx.sqlite than the one Room 3 brings.
    constraints {
        implementation(libs.androidx.work.room) { because("keeps background sync on the Room 2 the published builds ran") }
    }
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
}

// The demo sensor is for debug builds only (#310). This fails `verify` when the release runtime
// classpath reaches :core:demo, when the debug one no longer does (so the check still sees it), or
// when the main or release code, resources or keep rules name the demo package or its addresses. It reads the resolved
// dependency graph only, so no release build runs. release.yml also scans the release APK itself
// (tools/check_no_demo.py). The name avoids "release" so it needs no signing keys.
val checkNoDemoShipped = tasks.register("checkNoDemoShipped") {
    group = "verification"
    description = "Fails when a release build could reach the demo sensor (#310)"
    fun projectsOf(configuration: String) = configurations.named(configuration)
        .flatMap { it.incoming.resolutionResult.rootComponent }
        .map { root ->
            val seen = HashSet<ComponentIdentifier>()
            val queue = ArrayDeque(listOf(root))
            val paths = sortedSetOf<String>()
            while (queue.isNotEmpty()) {
                val component = queue.removeFirst()
                if (!seen.add(component.id)) continue
                (component.id as? ProjectComponentIdentifier)?.let { paths += it.projectPath }
                component.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach { queue += it.selected }
            }
            paths.joinToString("\n")
        }
    val releaseProjects = projectsOf("releaseRuntimeClasspath")
    val debugProjects = projectsOf("debugRuntimeClasspath")
    inputs.property("releaseProjects", releaseProjects)
    inputs.property("debugProjects", debugProjects)
    val shippedSources = files("src/main", "src/release").asFileTree.matching { include("**/*.kt", "**/*.java", "**/*.xml", "**/*.keep", "**/*.pro") }
    inputs.files(shippedSources).withPropertyName("shippedSources").withPathSensitivity(PathSensitivity.RELATIVE)
    val report = layout.buildDirectory.file("reports/checkNoDemoShipped.txt")
    outputs.file(report)
    doLast {
        val demo = ":core:demo"
        val problems = buildList {
            if (demo in releaseProjects.get().lines()) add("releaseRuntimeClasspath reaches $demo")
            if (demo !in debugProjects.get().lines()) add("debugRuntimeClasspath lost $demo, so this check no longer sees it")
            val markers = listOf("space.opensensor.demo", "FA:KE:")
            shippedSources.asFileTree.forEach { source ->
                val text = source.readText()
                markers.filter { it in text }.forEach { add("${source.path} names $it") }
            }
        }
        if (problems.isNotEmpty()) throw GradleException("The demo sensor can reach a release build (#310)\n" + problems.joinToString("\n"))
        report.get().asFile.writeText("release runtime projects\n${releaseProjects.get()}\n")
    }
}

// The app ships no public reading, real or made up (Discover reads the live feed only). This fails
// `verify` when the merged release assets, where Compose resources of every module land, hold a cells
// file of the public feed. The country outlines of :ui:map are Parquet too, but carry no `h3_index`.
// tools/check_no_cells_feed.py scans the built APK and the iOS app the same way.
val checkNoCellsFeedShipped = tasks.register("checkNoCellsFeedShipped") {
    group = "verification"
    description = "Fails when the release assets hold readings for the Discover map"
    val shippedAssets = objects.fileCollection()
    inputs.files(shippedAssets).withPropertyName("shippedAssets").withPathSensitivity(PathSensitivity.RELATIVE)
    val report = layout.buildDirectory.file("reports/checkNoCellsFeedShipped.txt")
    outputs.file(report)
    doLast {
        val files = shippedAssets.asFileTree.files.sortedBy { it.path }
        // Without the merged assets the check would pass on nothing.
        if (files.none { "composeResources" in it.invariantSeparatorsPath }) throw GradleException("No Compose resources in the release assets, so this check sees nothing")
        val cells = files.filter { it.extension == "parquet" && "h3_index" in it.readText(Charsets.ISO_8859_1) }
        if (cells.isNotEmpty()) throw GradleException("The release assets hold a public cells file\n" + cells.joinToString("\n"))
        report.get().asFile.writeText("${files.size} release assets, no cells file\n")
    }
    extra["shippedAssets"] = shippedAssets
}
// Every bundled file reaches the app under its own name and in its own bytes. The Android asset merge
// unzips a file that ends in `.gz` and drops that ending, so the app does not find it (the place search
// had no places on Android). This compares the Compose files of the shared modules with the merged assets.
val checkBundledFilesShipped = tasks.register("checkBundledFilesShipped") {
    group = "verification"
    description = "Fails when a bundled Compose file is missing from the release assets or changed there"
    val shippedAssets = objects.fileCollection()
    val sources = listOf("ui", "feature").map { group -> fileTree(rootDir.resolve(group)) { include("*/src/commonMain/composeResources/files/**") } }
    inputs.files(shippedAssets).withPropertyName("shippedAssets").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(sources).withPropertyName("bundledFiles").withPathSensitivity(PathSensitivity.RELATIVE)
    val report = layout.buildDirectory.file("reports/checkBundledFilesShipped.txt")
    outputs.file(report)
    doLast {
        fun nameOf(file: File) = file.invariantSeparatorsPath.substringAfter("/composeResources/").let { "files/" + it.substringAfter("files/") }
        val bundled = sources.flatMap { it.files }.filterNot { it.name.startsWith(".") }
        if (bundled.isEmpty()) throw GradleException("No bundled Compose files found, so this check sees nothing")
        val shipped = shippedAssets.asFileTree.files.filter { "/composeResources/" in it.invariantSeparatorsPath }.groupBy(::nameOf)
        val lost = bundled.filter { source -> shipped[nameOf(source)].orEmpty().none { it.readBytes().contentEquals(source.readBytes()) } }
        if (lost.isNotEmpty()) throw GradleException("The release assets lost or changed these bundled files\n" + lost.joinToString("\n"))
        report.get().asFile.writeText("${bundled.size} bundled files, all in the release assets\n")
    }
    extra["shippedAssets"] = shippedAssets
}
androidComponents {
    onVariants(selector().withName("release")) { variant ->
        val assets = variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.ASSETS)
        listOf(checkNoCellsFeedShipped, checkBundledFilesShipped).forEach { check ->
            check.configure { (extra["shippedAssets"] as ConfigurableFileCollection).from(assets) }
        }
    }
}
