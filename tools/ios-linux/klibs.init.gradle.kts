// For build.sh in this folder. Gives :core:publicfeed the H3 bindings that build.sh made, since Kotlin runs no
// cinterop for iOS on Linux, and adds :ios:shared:listIosKlibs. That task compiles every module of the iosArm64
// framework and writes their paths for the link.
gradle.afterProject {
    if (path == ":core:publicfeed") {
        dependencies.add("iosArm64MainImplementation", files(providers.environmentVariable("H3C_KLIB").get()))
    }
    if (path == ":ios:shared") {
        val klibs = configurations.getByName("iosArm64CompileKlibraries").incoming.files
        val list = layout.buildDirectory.file("linux-new/klibs.txt")
        tasks.register("listIosKlibs") {
            dependsOn("compileKotlinIosArm64")
            inputs.files(klibs)
            outputs.file(list)
            doLast { list.get().asFile.writeText(klibs.files.joinToString("\n", postfix = "\n")) }
        }
    }
}
