// The one list of sensor families and Thing kinds of both apps (AppFamilies), and the one call that
// installs them at launch. It is a Compose module because a family brings its Today hero (FamilyUi).
plugins {
    id("opensensor.kmp.compose-feature")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            // ThingKind, ThingKinds, and through it Metrics and DiscoverCollection.
            api(project(":core:thing"))
            // FamilyUi, HeroRegistry and the air family's hero.
            api(project(":feature:today"))
        }
    }
}
