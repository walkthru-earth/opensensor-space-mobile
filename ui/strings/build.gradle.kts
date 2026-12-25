import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.testing.Test

// The shared copy of the iOS app and the shared screens, in English and Arabic, one Compose
// resource catalogue for both apps (docs/screens.md, Copy and the info affordance). A word that
// more than one module shows lives here once, and Android screens in :app read it from here too.
// The host tests here are the repository copy lint. CopyLintTest reads every Compose resource and
// Android `strings.xml` in the repository, and PresentationLiteralsTest keeps English literals out
// of the shared presentation code (iOS, permissions, features). Both join `verify` through the convention plugin.
// opensensor.kmp.compose-feature sets the Android and iOS targets, Compose and the resources package.
// opensensor.kmp.compose-web adds the browser.
plugins {
    id("opensensor.kmp.compose-feature")
    id("opensensor.kmp.compose-web")
}

// Other modules read this catalogue, so its Res class is public (the convention keeps it internal).
compose.resources {
    publicResClass = true
}

kotlin {
    // DeviceMessageText maps the shared device messages and sync endings, and a byte count, to this catalogue.
    sourceSets.commonMain.dependencies {
        // UiText and every Res key hand out a StringResource, so readers such as :app get the type too.
        api(libs.compose.components.resources)
        implementation(project(":core:sync"))
        implementation(project(":core:units"))
    }
    // TranslationsTest reads the iOS purpose string catalogue (InfoPlist.xcstrings) as JSON.
    sourceSets.getByName("androidHostTest").dependencies {
        implementation(libs.kotlinx.serialization.json)
    }
}

// The host audits read other modules' source files rather than their compiled classes. Declare
// those files so edits invalidate an earlier passing test result locally and in the build cache.
val copyAuditInputs = rootProject.fileTree(rootProject.projectDir) {
    include(
        "**/src/*/res/values*/strings.xml",
        "**/src/*/composeResources/values*/strings.xml",
        "app/src/main/java/**/*.kt",
        "family/*/src/*Main/kotlin/**/*.kt",
        "feature/*/src/*Main/kotlin/**/*.kt",
        "ios/shared/src/commonMain/kotlin/**/*.kt",
        "ios/shared/src/iosMain/kotlin/**/*.kt",
        "ui/*/src/*Main/kotlin/**/*.kt",
        "app/src/main/res/xml/locales_config.xml",
        "ui/strings/repeated-keys.txt",
        "ui/strings/repeated-values.txt",
        "app/src/main/AndroidManifest.xml",
        "ios/App/Info.plist",
        "ios/App/InfoPlist.xcstrings",
        "ios/OpenSensor.xcodeproj/project.pbxproj",
    )
    exclude("**/build/**", "**/node_modules/**", "**/DerivedData/**", ".gradle/**", ".git/**", ".claude/**", ".idea/**", ".kotlin/**")
}

tasks.withType<Test>().configureEach {
    inputs.files(copyAuditInputs)
        .withPropertyName("repositoryCopyAndPresentation")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
