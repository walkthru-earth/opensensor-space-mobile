#!/usr/bin/env bash
# Builds the unsigned iPhone app on an x86_64 Linux computer (docs/ios.md, Build on Linux). Experimental.
#
#   tools/ios-linux/build.sh            the Kotlin framework, then the app
#   tools/ios-linux/build.sh --swift    the app only, with the framework of the last run
#
# It runs the unchanged Kotlin/Native compiler and tells it that its host is a Mac, because that compiler refuses
# Apple binaries on Linux. The iOS SDK comes from your own copy of Xcode, the linker from xtool. JetBrains does not
# support this. It never signs and never needs an Apple account. The result is ios/xtool/OpenSensor.ipa.
set -euo pipefail
cd "$(dirname "$0")/../.."
root=$PWD
fail() { echo "error: $*" >&2; exit 1; }

[ "$(uname -sm)" = "Linux x86_64" ] || fail "this script is for x86_64 Linux. On a Mac use Xcode."
for tool in java clang curl xtool; do
    command -v "$tool" >/dev/null || fail "$tool is not on PATH, see docs/ios.md, Build on Linux"
done
xcode=$(xtool xcode status | sed -n 's/^Path: //p')
[ -d "$xcode" ] || fail "xtool has no Xcode, see docs/ios.md, Build on Linux"
[ "$(xtool darwin-toolchain status | sed -n 's/^Darwin toolchain status: //p')" = "up to date" ] || xtool darwin-toolchain install
llvm=$(xtool darwin-toolchain status | sed -n 's/^Path: //p')/bin/llvm
[ -x "$llvm" ] || fail "xtool has no Darwin toolchain at $llvm"

stage=$root/ios/shared/build/linux
if [ "${1:-}" != --swift ]; then
    kotlin=$(sed -n 's/^kotlin = "\(.*\)"$/\1/p' gradle/libs.versions.toml)
    # The macOS distribution of the same version, for the iOS runtime that the Linux one leaves out. Move both together.
    [ "$kotlin" = 2.5.0 ] || fail "this script was tried with Kotlin 2.5.0 only. Set the version and the checksum here for $kotlin."
    mac_sha=70c5e9fd067b3f687ab9f176842b353972cbd675945cf2ed4a1f298c21112d19
    work=${OPENSENSOR_IOS_LINUX_DIR:-${XDG_CACHE_HOME:-$HOME/.cache}/opensensor-ios-linux}/$kotlin
    dist=$work/dist
    deps=$work/data/dependencies
    sdk=$xcode/Platforms/iPhoneOS.platform/Developer/SDKs/iPhoneOS.sdk
    mkdir -p "$deps" "$work/tools/usr/bin" "$work/h3" "$stage"

    if [ ! -e "$dist/ready" ]; then
        linux_dist=${KONAN_DATA_DIR:-$HOME/.konan}/kotlin-native-prebuilt-linux-x86_64-$kotlin
        # Any iOS compile makes Gradle download the Linux distribution.
        [ -d "$linux_dist" ] || ./gradlew --no-daemon :core:protocol:compileKotlinIosArm64
        rm -rf "$dist"
        cp -a --reflink=auto "$linux_dist" "$dist"
        name=kotlin-native-prebuilt-$kotlin-macos-aarch64.tar.gz
        curl -fL --retry 3 -o "$work/$name" \
            "https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-native-prebuilt/$kotlin/$name"
        echo "$mac_sha  $work/$name" | sha256sum -c -
        tar -xzf "$work/$name" --strip-components=1 -C "$dist" \
            "kotlin-native-prebuilt-macos-aarch64-$kotlin/konan/targets/ios_arm64"
        rm "$work/$name"
        touch "$dist/ready"
    fi

    # The compiler looks for Apple's tools and SDK in folders named by its properties.
    for tool in libtool:libtool-darwin ld:ld64.lld strip:strip dsymutil:dsymutil; do
        printf '#!/bin/sh\nexec "%s" %s "$@"\n' "$llvm" "${tool#*:}" >"$work/tools/usr/bin/${tool%%:*}"
        chmod +x "$work/tools/usr/bin/${tool%%:*}"
    done
    ln -sfn "$xcode/Toolchains/XcodeDefault.xctoolchain/usr/lib" "$work/tools/usr/lib"
    ln -sfn "$work/tools" "$deps/ios-tools"
    ln -sfn "$sdk" "$deps/ios-sdk"
    [ -e "$deps/.extracted" ] || printf 'ios-tools\nios-sdk\n' >"$deps/.extracted"
    property() { sed -n "s/^$1 *= *//p" "$dist/konan/konan.properties" | head -1; }
    llvm_home=$(property llvm.linux_x64.user)
    libffi=$(property libffiDir.linux_x64)
    [ -n "$llvm_home" ] && [ -n "$libffi" ] || fail "konan.properties of Kotlin $kotlin has another layout"
    host=("-Dos.name=Mac OS X" -Dos.arch=arm64 -Djdk.util.jar.enableMultiRelease=false)
    overrides="llvmHome.macos_arm64=$llvm_home;libffiDir.macos_arm64=$libffi"
    overrides+=";dependencies.macos_arm64=$llvm_home $libffi;dependencies.macos_arm64-ios_arm64="
    overrides+=";targetToolchain.macos_arm64-ios_arm64=ios-tools;additionalToolsDir.macos_arm64=ios-tools"
    overrides+=";targetSysRoot.ios_arm64=ios-sdk"

    echo "== H3 for :core:publicfeed"
    native=$root/core/publicfeed/src/nativeInterop
    rm -f "$work"/h3/*
    for file in "$native"/h3c/lib/*.c; do
        clang -c -O2 -fPIC -target arm64-apple-ios15.5 -isysroot "$sdk" -DH3_HAVE_VLA -I "$native/h3c/include" \
            "$file" -o "$work/h3/$(basename "$file" .c).o"
    done
    ZERO_AR_DATE=1 "$llvm" libtool-darwin -static -o "$work/h3/libh3.a" "$work"/h3/*.o
    KONAN_USE_INTERNAL_SERVER=1 "$dist/bin/cinterop" "${host[@]}" -Xoverride-konan-properties "$overrides" \
        -Xkonan-data-dir "$work/data" -target ios_arm64 -def "$native/cinterop/h3c.def" \
        -compiler-option "-I$native/h3c/include" -libraryPath "$work/h3" -o "$work/h3c.klib"

    echo "== Kotlin modules"
    rm -rf "$stage"
    PLATFORM_NAME=iphoneos ARCHS=arm64 BUILT_PRODUCTS_DIR=$stage UNLOCALIZED_RESOURCES_FOLDER_PATH=. \
        CONFIGURATION=Release H3C_KLIB=$work/h3c.klib \
        ./gradlew --no-daemon --max-workers="${WORKERS:-3}" --no-configuration-cache \
        -I tools/ios-linux/klibs.init.gradle.kts \
        :ios:shared:listIosKlibs :ios:shared:syncComposeResourcesForIos
    # Gradle takes the H3 klib for a bundle of resources too and unpacks it there.
    rm -rf "$stage/compose-resources/default"

    echo "== Framework, this can take half an hour and needs about 14 GB of free memory"
    app_klib=$root/ios/shared/build/classes/kotlin/iosArm64/main/klib/shared
    [ -d "$app_klib" ] || fail "no klib of :ios:shared at $app_klib"
    libraries=()
    while IFS= read -r klib; do
        case $klib in
            "" | */klib/platform/* | */klib/common/* | *.jar) ;;
            *) libraries+=(-library "$klib") ;;
        esac
    done <"$stage/klibs.txt"
    KONAN_USE_INTERNAL_SERVER=1 "$dist/bin/kotlinc-native" "${host[@]}" -J-Xmx7g \
        "-Xoverride-konan-properties=$overrides" "-Xkonan-data-dir=$work/data" -opt -Xadd-light-debug=disable \
        -target ios_arm64 -produce framework -Xstatic-framework -Xbinary=bundleId=space.opensensor.shared \
        "-Xinclude=$app_klib" -library "$app_klib" "${libraries[@]}" -o "$stage/OpenSensorShared"
fi

[ -d "$stage/OpenSensorShared.framework" ] || fail "no framework yet, run this script without --swift first"
echo "== App"
cd ios
xtool dev build --configuration release --ipa
