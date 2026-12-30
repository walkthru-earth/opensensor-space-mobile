// The public Discover feed (docs/devices-and-discovery.md Part 2). `commonMain` holds the feed port,
// the Parquet feed reader (the portable :core:parquet reader, so Android and iOS share one path),
// the H3 interface, the viewport cover and the colour scale. `jvmMain`
// binds H3 to com.uber:h3. `iosMain` holds the iOS H3 binding and `wasmJsMain` the h3-js one. The live OpenAQ aggregates feed reads
// over :core:net HTTP ranges and folds daily rows with kotlinx-datetime local dates.
plugins {
    id("opensensor.kmp.library")
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":core:parquet"))
            // ByteBudgetLru and MemoryPressure bound the kept daily rows (#61).
            api(project(":core:storage"))
            // The discover Collection is read with the shared STAC model (Scale, ThingCollection).
            api(project(":core:model"))
            // OpenAqAggregatesFeed takes an HttpRangeEngine and reads through HttpRangeSource.
            api(project(":core:net"))
            // Daily rows carry a thing local date (CellRow.date, DailyCellFold).
            api(libs.kotlinx.datetime)
            implementation(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            // Tests only. The fixtures are described by the air family's scales.
            implementation(project(":family:air"))
            implementation(project(":core:net:testkit"))
            implementation(libs.kotlinx.coroutines.test)
        }
        jvmMain.dependencies {
            implementation(libs.h3)
        }
        wasmJsMain.dependencies {
            npm("h3-js", libs.versions.h3Js.get())
        }
        jvmTest.dependencies {
            implementation(libs.junit)
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

// H3 on iOS. The vendored H3 C library (src/nativeInterop/h3c, v4.5.0, the reference of the
// stac-opensensor profile, com.uber:h3 4.5.1 on Android) is compiled per iOS target with xcrun clang into a static library, which
// cinterop binds and embeds in the klib, so the Xcode project needs no extra step.
// The build needs xcrun and the iOS SDKs, so it is left out when the build skips iOS (Linux, a Mac
// without Xcode, or `opensensor.skipIos=true`). The iOS compiles of this module then fail on `h3c`,
// and the gates turn off its iOS metadata compile (build-logic Gates.kt).
val h3Source = layout.projectDirectory.dir("src/nativeInterop/h3c")
if (iosBuildsEnabled) {
    kotlin {
        targets.withType<org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget>().configureEach {
            val (sdk, triple) = when (konanTarget.name) {
                "ios_arm64" -> "iphoneos" to "arm64-apple-ios15.5"
                "ios_simulator_arm64" -> "iphonesimulator" to "arm64-apple-ios15.5-simulator"
                else -> error("no H3 build for $konanTarget")
            }
            val out = layout.buildDirectory.dir("h3c/$name")
            val buildH3 = tasks.register<Exec>("buildH3${name.replaceFirstChar { it.uppercase() }}") {
                inputs.dir(h3Source).withPropertyName("h3Source")
                outputs.dir(out).withPropertyName("h3Library")
                val outDir = out.get().asFile
                val src = h3Source.asFile
                doFirst { outDir.mkdirs() }
                // libtool writes the time of each object file into the library. With dates of zero the same
                // sources give the same bytes, so the modules above this one can come from the build cache.
                commandLine(
                    "sh",
                    "-c",
                    "set -e; for f in \"$src\"/lib/*.c; do " +
                        "xcrun --sdk $sdk clang -c -O2 -fPIC -target $triple -DH3_HAVE_VLA -I \"$src/include\" \"\$f\" -o \"$outDir/\$(basename \"\$f\" .c).o\"; " +
                        "done; rm -f \"$outDir/libh3.a\"; ZERO_AR_DATE=1 xcrun libtool -static -o \"$outDir/libh3.a\" \"$outDir\"/*.o",
                )
            }
            compilations.getByName("main").cinterops.create("h3c") {
                definitionFile.set(project.file("src/nativeInterop/cinterop/h3c.def"))
                includeDirs(h3Source.dir("include").asFile)
                extraOpts("-libraryPath", out.get().asFile.absolutePath)
            }
            // The klib embeds the library, and cinterop finds it by a path that Gradle does not follow.
            tasks.named("cinteropH3c${name.replaceFirstChar { it.uppercase() }}") {
                inputs.files(buildH3).withPropertyName("h3Library")
            }
        }
    }
}

// The test fixtures of this module (tools/discover-fixture). Every number in them is made up, so they
// live in commonTest and no app module reads them (:app:checkNoCellsFeedShipped). The common tests read
// them from here on the JVM and in the simulator, which sees the host file system. `SIMCTL_CHILD_`
// variables reach the simulator process without the prefix. A browser gets them over HTTP.
val fixtureRoot = layout.projectDirectory.dir("src/commonTest/fixtures").asFile
tasks.withType<Test>().configureEach {
    systemProperty("publicfeed.fixture.root", fixtureRoot.absolutePath)
    inputs.dir(fixtureRoot).withPropertyName("publicfeedFixtures")
}
webTestFixtures(layout.projectDirectory.dir("src/commonTest/fixtures"))
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest>().configureEach {
    environment("SIMCTL_CHILD_PUBLICFEED_FIXTURE_ROOT", fixtureRoot.absolutePath)
    inputs.dir(fixtureRoot).withPropertyName("publicfeedFixtures")
}
