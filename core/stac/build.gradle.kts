// The STAC File Item of a synced device file, as the stac-opensensor v0.1.0 profile describes it
// (#190). The board writes the Item, the phone regenerates it to check it. A pure function over the
// verified file bytes, its footer and its board template. It never uploads, reads Room or touches the
// network. Geometry comes from H3 cells only, never coordinates.
plugins {
    id("opensensor.kmp.library")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            // The verified file, its footer and its UTC column readers.
            api(project(":core:history"))
            // H3 cell polygons and the union of visited cells.
            api(project(":core:publicfeed"))
            // SHA-256 for file:checksum.
            implementation(project(":core:protocol"))
            implementation(libs.kotlinx.serialization.json)
        }
        jvmTest.dependencies {
            implementation(libs.junit)
            // Items validate against the profile and extension JSON schemas copied from stac-opensensor.
            implementation(libs.json.schema.validator)
        }
    }
}

// The files copied from stac-opensensor live once, under src/commonTest/fixtures. The common tests read
// them on the JVM and in the simulator, which sees the host file system. `SIMCTL_CHILD_` variables
// reach the simulator process without the prefix.
val stacFixtureRoot = layout.projectDirectory.dir("src/commonTest/fixtures/stac-opensensor").asFile
tasks.withType<Test>().configureEach {
    systemProperty("stac.fixture.root", stacFixtureRoot.absolutePath)
    inputs.dir(stacFixtureRoot).withPropertyName("stacFixtures")
}

webTestFixtures(layout.projectDirectory.dir("src/commonTest/fixtures/stac-opensensor"))

// FirmwareCollectionStorageTest and FirmwareCollectionCasesTest read the firmware Collection cases and
// the board templates they name from outside the build, so a cached result never stands in for a run
// against other firmware bytes. The candidates are the OPENSENSOR_FIRMWARE_DIR checkout and every
// sibling folder the tests look for, missing ones included.
val firmwareDir = providers.environmentVariable("OPENSENSOR_FIRMWARE_DIR")
val firmwareCollectionCases = files(
    firmwareDir.map { dir -> listOf(File(dir, "tools/fixtures/stac/collection_cases.json"), File(dir, "tools/fixtures/stac/templates")) }
        .orElse(emptyList()),
    generateSequence(projectDir) { it.parentFile }.flatMap { dir ->
        sequenceOf("collection_cases.json", "templates").map { File(dir, "opensensor-space-firmware/tools/fixtures/stac/$it") }
    }.toList(),
)
tasks.withType<Test>().configureEach {
    inputs.property("firmwareDirSet", firmwareDir.map { true }.orElse(false))
    inputs.files(firmwareCollectionCases)
        .withPropertyName("firmwareCollectionCases")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest>().configureEach {
    environment("SIMCTL_CHILD_STAC_FIXTURE_ROOT", stacFixtureRoot.absolutePath)
    inputs.dir(stacFixtureRoot).withPropertyName("stacFixtures")
}
