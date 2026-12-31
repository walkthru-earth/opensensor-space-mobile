# Contributing

## Get the code

```sh
git clone https://github.com/walkthru-earth/opensensor-space-mobile.git
cd opensensor-space-mobile
```

## Mac setup (Apple Silicon)

Everything comes from Homebrew. Android Studio is optional. On an Intel Mac, Homebrew lives in
`/usr/local` instead of `/opt/homebrew`, so change the paths below.

```sh
brew install openjdk@25 pre-commit
brew install --cask android-commandlinetools
sudo ln -sfn /opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk /Library/Java/JavaVirtualMachines/openjdk-25.jdk
```

The `ln` step is Homebrew's own caveat. It lets Gradle, Xcode and the git hooks find the JDK without
your shell. Then add this to `~/.zshenv` and open a new terminal.

```sh
export JAVA_HOME="/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home"
export ANDROID_HOME="/opt/homebrew/share/android-commandlinetools"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
```

Then install the [Android SDK packages](#android-sdk-packages).

## Linux setup (x86_64)

The Android app, the web app and all their checks build on Linux. The iOS app needs a Mac with Xcode, and the
gate skips it. An experimental way to build it here is in [docs/ios.md](docs/ios.md#build-on-linux). These steps need no root. [Pixi](https://pixi.sh) brings the JDK and `pre-commit`, on every
distribution the same. [Install Pixi](https://pixi.sh/latest/installation/) first and open a new terminal.

```sh
pixi global install "openjdk=25" pre-commit
```

Add this to your shell profile, such as `~/.bashrc`, and open a new terminal.

```sh
export JAVA_HOME="$HOME/.pixi/envs/openjdk/lib/jvm"
export ANDROID_HOME="$HOME/Android/Sdk"
export PATH="$HOME/.pixi/bin:$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"
```

An IDE or a Git client that you start from the desktop does not read `~/.bashrc`. Start it from this terminal, or
set the same variables for your login session. Otherwise the push hook may not find the JDK.

Download the "Command line tools only" zip for Linux from
[developer.android.com/studio](https://developer.android.com/studio#command-line-tools-only). In the folder of the
download, unpack it to where the SDK expects it. Then install the packages of the next section.

```sh
mkdir -p "$ANDROID_HOME/cmdline-tools"
unzip commandlinetools-linux*_latest.zip -d "$ANDROID_HOME/cmdline-tools"
mv "$ANDROID_HOME/cmdline-tools/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
```

A JDK 25 from your distribution works too, when it has `javac`. Some install only the runtime by default.

## Android SDK packages

Once per machine, on a Mac and on Linux. Read the
[Android SDK licence](https://developer.android.com/studio/terms) first. The current `sdkmanager` does not ask,
it records that you accept the licence when it installs a package.

```sh
sdkmanager "platform-tools" "platforms;android-37.2" "build-tools;36.0.0"
```

## The gate

Once per clone, install the git hooks. Then run the gate. It must be green before a commit.

```sh
tools/setup-hooks.sh
./gradlew --no-daemon verify
```

The commit hook checks formatting, ktlint and secrets. The push hook runs the same `verify`.
It skips it only when a branch changes nothing but documents without a test.

`verify` runs the iOS checks too on a Mac with Xcode. CI uses Xcode 27.2. Without Xcode it skips them and
prints a notice. Put `opensensor.skipIos=true` in `~/.gradle/gradle.properties` to skip them without it.
Linux always skips them and needs no setting.

The shared modules also run their tests in headless Chrome. This is a gate of its own, because `verify`
needs no browser. Install Google Chrome, which CI uses too, and set `CHROME_BIN` when it is not where the
system installs it. Do not use Chrome for Testing, the build that npm tools download. It fails `:web:smokeWebSite`,
because its map workers ask for their script again (158 and 159 on Linux, 2026-12-31).

```sh
./gradlew --no-daemon verifyWeb
```

`FirmwareTemplatesTest`, `FirmwareNoticesTest`, `FirmwareCollectionCasesTest` and
`FirmwareCollectionStorageTest` compare the bundled board templates, the notice bits and the Collection
cases with the firmware repository. They run when `opensensor-space-firmware` is cloned next to this
repository, or when `OPENSENSOR_FIRMWARE_DIR` names a checkout of it, and skip otherwise. CI always runs
them at the commit `verify.yml` pins.

## Send a change

Read [AGENTS.md](AGENTS.md) for the rules every change keeps, then the document of the part you change,
from [docs/README.md](docs/README.md). Work on a branch and open a pull request against `main`. Update
the document that states what you changed in the same pull request. CI runs the gate again.

Why the build needs JDK 25, and the rest of the build and CI, are in
[docs/build-and-release.md](docs/build-and-release.md).

To add your own board or sensor without changing the app, start with [docs/your-first-board.md](docs/your-first-board.md).
