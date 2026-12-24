// The Thing plugin contract (#219): ThingKind, its DataSource and PublishPolicy, the ThingKinds
// registry of a plain list, the opensensor-board kind (#222), and the
// PublishGate, the one caller of FileItems (#224). Pure commonMain for JVM and iOS, no network.
plugins {
    id("opensensor.kmp.library")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            // Capability and the board templates.
            api(project(":core:model"))
            // DeviceInfo and the advertised BLE service and mDNS type the board kind recognizes.
            api(project(":core:protocol"))
            // DeviceCapabilities, which the board kind reads from INFO.
            api(project(":core:history"))
            // ThingSource, the per Thing row a kind builds in sourceFor.
            api(project(":core:sync"))
            // FileItems, which only PublishGate calls.
            api(project(":core:stac"))
            // The public feed a RemoteFeed kind reads.
            api(project(":core:publicfeed"))
        }
        commonTest.dependencies {
            implementation(project(":core:thing:testkit"))
            // The air family, whose capabilities a recognized board has, test only.
            implementation(project(":family:air"))
            implementation(libs.kotlinx.serialization.json)
        }
    }
}
