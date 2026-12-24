// Board templates that are neither bundled nor known yet (docs/history-pipeline.md). `BoardDescriptors`
// fetches the template a board serves over `GET_DESCRIPTOR` (#191) and keeps it in a `BlockStore`.
// `TemplateHrefs` fetches the template a file footer links to, under the network switch (#260). Both
// hand what they verify to History's `ServedTemplates`. They sit above :core:history, :core:sync and
// :core:net, so History itself compiles against neither the link stack nor HTTP.
plugins {
    id("opensensor.kmp.library")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            // ServedTemplates, TemplateLink and the BoardTemplate they hold.
            api(project(":core:history"))
            // BoardDescriptors.ensure takes the open DeviceSession and reads GET_DESCRIPTOR through it.
            api(project(":core:sync"))
            // The template cache is a BlockStore, and TemplateHrefs takes an HttpRangeEngine.
            api(project(":core:net"))
            api(libs.kotlinx.coroutines.core)
        }
        commonTest {
            // opensensorFooterJson, the firmware footer the end to end href test writes.
            kotlin.srcDir(rootProject.file("core/history/src/legacyFooterFixtures/kotlin"))
        }
        commonTest.dependencies {
            implementation(project(":core:net:testkit"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
