// USB sync over a sensor's serial console (docs/transports.md, USB serial console). A byte stream
// port, the reader and client of the read only `parquet` commands, and the collector that hands each
// file to the shared archive path of `:core:sync`. A platform adapter opens the port. None exists yet.
plugins {
    id("opensensor.kmp.library")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            // ArchiveCollector, SyncEngine.storeWhole and DisconnectCause, and through it the archive and the frames.
            api(project(":core:sync"))
        }
        commonTest.dependencies {
            implementation(project(":core:storage:testkit"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
