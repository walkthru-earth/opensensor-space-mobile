import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest

// Files a person chooses, taken into the shared archive (docs/sync-engine.md, Files a person chooses).
// The reader of the phone's own stored zip, the rules that place a single file by what it holds, and the
// importer that hands each one to the archive path of `:core:sync`. It opens no file picker and has no screen.
plugins {
    id("opensensor.kmp.library")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            // ArchiveCollector and SyncEngine.storeWhole, and through them the archive.
            api(project(":core:sync"))
            // The footer origin, the event time and the indexer that History reads files with.
            api(project(":core:history"))
            implementation(libs.kotlinx.datetime)
        }
        commonTest.dependencies {
            implementation(project(":core:storage:testkit"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

// Three files real boards wrote, which live once in :core:stac. The simulator process sees the host file
// system, and `SIMCTL_CHILD_` variables reach it without the prefix.
val goldenFiles = rootProject.layout.projectDirectory.dir("core/stac/src/commonTest/fixtures/stac-opensensor/spec/fixtures/golden")
tasks.withType<Test>().configureEach {
    systemProperty("golden.root", goldenFiles.asFile.absolutePath)
    inputs.dir(goldenFiles).withPropertyName("goldenFiles")
}
tasks.withType<KotlinNativeSimulatorTest>().configureEach {
    environment("SIMCTL_CHILD_GOLDEN_ROOT", goldenFiles.asFile.absolutePath)
    inputs.dir(goldenFiles).withPropertyName("goldenFiles")
}
webTestFixtures(goldenFiles)
