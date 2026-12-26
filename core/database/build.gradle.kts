// The one Room database of both phones (docs/data-model.md, #100). Entities, DAOs, migrations and the
// Room adapters of the archive ports (`RoomArchiveIndex`, `RoomPrunedFiles`) live in `commonMain`.
// Android and iOS open the same schema, version and file format through the bundled SQLite driver.
// iosMain also holds the one time import of the older iOS receipts. This is the only module with
// Room, so it targets Android and iOS (Room ships separate artifacts) and has no JVM target.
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
            implementation(libs.androidx.sqlite.bundled)
            api(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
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
}

// Database files the app wrote with Room 2 (src/commonTest/fixtures/room2). The host tests read them from
// here, and so does the simulator, which sees the host file system. `SIMCTL_CHILD_` variables reach it
// without the prefix.
val databaseFixtures = layout.projectDirectory.dir("src/commonTest/fixtures")
tasks.withType<Test>().configureEach {
    systemProperty("database.fixture.root", databaseFixtures.asFile.absolutePath)
    inputs.dir(databaseFixtures).withPropertyName("databaseFixtures")
}
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest>().configureEach {
    environment("SIMCTL_CHILD_DATABASE_FIXTURE_ROOT", databaseFixtures.asFile.absolutePath)
    inputs.dir(databaseFixtures).withPropertyName("databaseFixtures")
}
