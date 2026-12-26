// The one Room database of the apps (docs/data-model.md, #100). Entities, DAOs, migrations and the
// Room adapters of the archive ports (`RoomArchiveIndex`, `RoomPrunedFiles`) live in `commonMain`.
// Android and iOS open the same schema, version and file format through the bundled SQLite driver, in
// `phoneMain`. The browser has a driver of its own over SQLite in a worker, in `wasmJsMain`.
// iosMain also holds the one time import of the older iOS receipts. This is the only module with
// Room, so it targets Android (Room ships a separate artifact), iOS and the browser, and has no JVM target.
plugins {
    id("opensensor.kmp.android-library")
    alias(libs.plugins.ksp)
    alias(libs.plugins.androidx.room)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            // ArchiveIndex, PrunedFiles and ArchiveRecord are the ports this module adapts.
            api(project(":core:archive"))
            // HistoryTiers and DerivedDays are the History ports RoomHistoryTiers and RoomDerivedDays adapt (#304).
            api(project(":core:history"))
            // Public adapters implement its ports (KnownDevice, RoomListCursors, RoomThingPlaces, RoomThingSources).
            api(project(":core:sync"))
            api(libs.androidx.room.runtime)
            // The one spelling of a SQLite call that waits in the browser and does not on the phones.
            implementation(libs.androidx.sqlite.async)
            api(libs.kotlinx.coroutines.core)
        }
        for (phone in listOf(androidMain, iosMain)) {
            phone {
                kotlin.srcDir("src/phoneMain/kotlin")
                dependencies { implementation(libs.androidx.sqlite.bundled) }
            }
        }
        wasmJsMain.dependencies {
            // SQLite itself, for src/wasmJsMain/resources/sqlite-worker.mjs.
            implementation(npm("@sqlite.org/sqlite-wasm", libs.versions.sqliteWasm.get()))
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
        // Tests that read and write database files or need more than one thread.
        for (phone in listOf(androidHostTest, iosTest)) phone { kotlin.srcDir("src/phoneTest/kotlin") }
        androidHostTest.dependencies {
            // The bundled driver's natives for the host JVM, as the Android unit tests use.
            implementation(libs.androidx.sqlite.bundled.jvm)
        }
    }
}

room3 {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    add("kspAndroid", libs.androidx.room.compiler)
    add("kspIosArm64", libs.androidx.room.compiler)
    add("kspIosSimulatorArm64", libs.androidx.room.compiler)
    add("kspWasmJs", libs.androidx.room.compiler)
}

// The browser tests start the file worker whose lock the database follows (WebDatabase).
webTestFixtures(rootProject.layout.projectDirectory.dir("core/storage/worker"))

// Database files the app wrote with Room 2 (src/phoneTest/fixtures/room2). The host tests read them from
// here, and so does the simulator, which sees the host file system. `SIMCTL_CHILD_` variables reach it
// without the prefix.
val databaseFixtures = layout.projectDirectory.dir("src/phoneTest/fixtures")
tasks.withType<Test>().configureEach {
    systemProperty("database.fixture.root", databaseFixtures.asFile.absolutePath)
    inputs.dir(databaseFixtures).withPropertyName("databaseFixtures")
}
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest>().configureEach {
    environment("SIMCTL_CHILD_DATABASE_FIXTURE_ROOT", databaseFixtures.asFile.absolutePath)
    inputs.dir(databaseFixtures).withPropertyName("databaseFixtures")
}
