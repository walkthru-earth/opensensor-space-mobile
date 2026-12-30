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

Once per machine, accept the SDK licences and install the SDK packages the build uses.

```sh
yes | sdkmanager --licenses
sdkmanager "platform-tools" "platforms;android-37.2" "build-tools;36.0.0"
```

## Linux

CI runs the Android part of the gate on Ubuntu with a Temurin JDK 25, so the Android app builds there. The
iOS app needs a Mac. There are no tested setup steps for a Linux computer. You need the same JDK, Android
SDK and `pre-commit` as above.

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

The shared modules also run their tests in headless Chrome. This is a gate of its own, because `verify`
needs no browser. Set `CHROME_BIN` when Chrome is not where the system installs it.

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
