// Convention plugins. The Kotlin, Android, Compose and AboutLibraries Gradle plugins are
// compileOnly: the root build declares them once (`apply false`), so every module and these
// conventions share the same plugin classloader.
plugins {
    `kotlin-dsl`
}

dependencies {
    compileOnly(libs.kotlin.gradle.plugin)
    compileOnly(libs.android.gradle.api)
    compileOnly(libs.compose.gradle.plugin)
    compileOnly(libs.aboutlibraries.gradle.plugin)
    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }

gradlePlugin {
    plugins {
        register("kmpLibrary") {
            id = "opensensor.kmp.library"
            implementationClass = "KmpLibraryConventionPlugin"
        }
        register("jvmLibrary") {
            id = "opensensor.jvm.library"
            implementationClass = "JvmLibraryConventionPlugin"
        }
        register("iosFramework") {
            id = "opensensor.kmp.ios-framework"
            implementationClass = "IosFrameworkConventionPlugin"
        }
        register("kmpAndroidLibrary") {
            id = "opensensor.kmp.android-library"
            implementationClass = "KmpAndroidLibraryConventionPlugin"
        }
        register("androidApplication") {
            id = "opensensor.android.application"
            implementationClass = "AndroidApplicationConventionPlugin"
        }
        register("composeFeature") {
            id = "opensensor.kmp.compose-feature"
            implementationClass = "ComposeFeatureConventionPlugin"
        }
        register("composeWeb") {
            id = "opensensor.kmp.compose-web"
            implementationClass = "ComposeWebConventionPlugin"
        }
        register("webApp") {
            id = "opensensor.web-app"
            implementationClass = "WebAppConventionPlugin"
        }
    }
}
