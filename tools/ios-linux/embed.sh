#!/bin/sh
# The Kotlin build phase of ios/OpenSensor.xcodeproj on Linux. Gives the build the framework and the Compose
# resources that build.sh in this folder made. On a Mac that phase runs Gradle instead.
set -eu
stage=$SRCROOT/shared/build/linux
if [ "$CONFIGURATION" != Release ] || [ ! -s "$stage/OpenSensorShared.framework/OpenSensorShared" ]; then
    echo "error: run tools/ios-linux/build.sh, which builds the Release app" >&2
    exit 1
fi
frameworks=$SRCROOT/shared/build/xcode-frameworks/$CONFIGURATION/$SDK_NAME
resources=$BUILT_PRODUCTS_DIR/$UNLOCALIZED_RESOURCES_FOLDER_PATH
mkdir -p "$frameworks" "$resources"
rm -rf "$frameworks/OpenSensorShared.framework" "$resources/compose-resources"
cp -R "$stage/OpenSensorShared.framework" "$frameworks/"
cp -R "$stage/compose-resources" "$resources/"
