// Drift checks of version pins that live outside the version catalog: the ktlint hook, the firmware
// commit in the workflows, the CI pre-commit pin, the vendored H3 C library, h3-js and the npm packages
// in the notices of the web app. PolicyHostsTest also checks the hosts in the code against the privacy
// policies, and WebSiteTest and WebPublishTest run the scripts that lay the web app out, check it and publish it. Tests only. They read the checkout and join `verify` through the JVM convention (docs/build-and-release.md).
plugins {
    id("opensensor.jvm.library")
}

val repoDir: File = rootDir
tasks.test {
    // The Kotlin plugin writes yarn.lock when a browser build runs too.
    mustRunAfter(":kotlinWasmStoreYarnLock")
    systemProperty("opensensor.repoDir", repoDir.absolutePath)
    inputs.files(
        "$repoDir/gradle/libs.versions.toml",
        "$repoDir/tools/hooks/ktlint.sh",
        "$repoDir/tools/ci/requirements.txt",
        "$repoDir/.github/workflows/verify.yml",
        "$repoDir/.github/workflows/release.yml",
        "$repoDir/.github/workflows/web-publish.yml",
        "$repoDir/.github/dependabot.yml",
        "$repoDir/core/publicfeed/src/nativeInterop/h3c/include/h3api.h",
        "$repoDir/kotlin-js-store/wasm/yarn.lock",
        fileTree("$repoDir/config/aboutlibraries-web"),
    ).withPropertyName("pinnedFiles").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(
        "$repoDir/docs/privacy-policy.md",
        "$repoDir/docs/privacy-policy-web.md",
        "$repoDir/docs/privacy-policy-ar.md",
        fileTree("$repoDir/web/src/wasmJsMain/resources"),
        fileTree(repoDir) {
            include("app/src/main/**/*.kt", "ios/App/**/*.swift", "ui/map/src/commonMain/composeResources/files/basemap/*.json")
            for (root in listOf("core", "family", "feature", "ios", "ui")) include("$root/**/src/*Main/**/*.kt")
            include("web/src/*Main/**/*.kt")
            exclude("**/build/**")
        },
    ).withPropertyName("policyHosts").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(listOf("web_site.py", "web_publish.py", "check_web_bundle.py", "check_no_demo.py", "check_no_cells_feed.py").map { "$repoDir/tools/$it" })
        .withPropertyName("webSiteTools").withPathSensitivity(PathSensitivity.RELATIVE)
}
