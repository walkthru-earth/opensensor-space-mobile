// The block store in memory that the net, history, publicfeed, templates and app tests cache in. Tests only.
plugins {
    id("opensensor.kmp.library")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":core:net"))
        }
    }
}
