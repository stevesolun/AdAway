# Contributing to AdAway

:+1::tada: First off, thanks for taking the time to contribute! :tada::+1:

The following is a set of guidelines for contributing to AdAway.
These are mostly guidelines, not rules.
It will help you to understand the project, find answers, deal with the source code and interact with maitainers.
The project is open to any kind of contribution so feel free to share your ideas and participate to the development.

#### Table of contents

[I don't want to read this whole thing, I just have a question!!!](#i-dont-want-to-read-this-whole-thing-i-just-have-a-question)

[What should I know before I get started?](#what-should-i-know-before-i-get-started)
* [Discovering the project structure](#discovering-the-project-structure)
* [Building the project](#building-the-project)

[How can I contribute?](#how-can-i-contribute)
* [Reporting bugs](#reporting-bugs)
* [Suggesting enhancements](#suggesting-enhancements)
* [Translating to your language](#translating-to-your-language)
* [Your first code contribution](#your-first-code-contribution)

[Style guidelines](#style-guidelines)
* [Git commit messages](#git-commit-messages)
* [Kotlin style guidelines](#kotlin-style-guidelines)
* [Java test style guidelines](#java-test-style-guidelines)
* [XML style guidelines](#xml-style-guidelines)

[Additional notes](#additional-notes)
* [tcpdump and webserver modules](#tcpdump-and-webserver-modules)

## I don't want to read this whole thing I just have a question!!!

> **Note:** Please don't file an issue to ask a question. You'll get faster results by using the resources below.

We have a dedicated forum with a welcoming community and a wiki to answer your questions:

* [Check the common issues and solutions on the wiki](https://github.com/AdAway/AdAway/wiki/Solutions)
* [Read and post on the dedicated developer forum](https://forum.xda-developers.com/showthread.php?t=2190753)

## What should I know before I get started?

### Discovering the project structure

See the [project structure](README.md#module-structure) for the active modules
and the boundary between shipped code and historical native sources.

### Building the project

Building the project requires JDK 21, Android SDK platform 36, SDK Build-Tools 36.0.0,
and NDK 27.2.12479018.

#### Building with Gradle
1. Install JDK 21 and the Android SDK. In [Android Studio](https://developer.android.com/studio/),
use SDK Manager to select the versions above and Android SDK Command-Line Tools;
select JDK 21 as the Gradle JDK. For a command-line-only setup, follow the
[Command-Line Tools installation instructions](https://developer.android.com/tools/sdkmanager)
to place SDK Manager at `cmdline-tools/latest/bin/sdkmanager` inside your SDK.
2. Set the paths to your JDK and SDK, then install the required packages.
Review and accept the SDK licenses when prompted:

```sh
export JAVA_HOME="/path/to/jdk-21"
export ANDROID_HOME="/path/to/android-sdk"
export PATH="$JAVA_HOME/bin:$PATH"

"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$ANDROID_HOME" --install \
  "platform-tools" "platforms;android-36" "build-tools;36.0.0" "ndk;27.2.12479018"
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$ANDROID_HOME" --licenses
```

3. Launch a debug build:
`./gradlew assembleDebug`

Without release signing properties, this uses the local debug key.
For signed production builds and their required signing and update-trust inputs,
follow the [release guide](RELEASING.md). Release trust checks remain required.

Debug builds also use the debug signing configuration when release signing
properties are supplied; see [debug signing isolation](RELEASING.md#4-building-release-apk).

The first full build of the apk can take a lot of time, about 20 minutes, whereas an incremental build of the `app` module takes less than a dozen seconds.

#### Running on an emulator

Install the debug build on a disposable emulator with `./gradlew installDebug`.
Choose VPN mode in onboarding and accept Android's VPN consent prompt. No source
change or root-check bypass is needed for non-root operation. For screenshot
capture, follow the [UX matrix instructions](README.md#ux-matrix-review-packet).

## How can I contribute?

### Reporting bugs

> **Note:** For this fork, [search its issues](https://github.com/stevesolun/AdAway/issues) before filing a new report. Upstream AdAway has a separate tracker.

#### How do I submit a (good) bug report?

* **Use a clear and descriptive title** for the issue to identify the problem.
* **Describe the exact steps which reproduce the problem** in the most detailed way possible.
* **Provide specific examples to demonstrate the steps**.
Include hosts sources or domains you use, web pages URL you test.
* **Describe the behavior you observed after following the steps** and point out what exactly is the problem with that behavior.
* **Explain which behavior you expected to see instead and why.**
* **If you're reporting that AdAway crashed**, include a logcat.
Use `adb logcat` if you have developer settings enabled on your device or use any application like [CatLog](https://play.google.com/store/apps/details?id=com.nolanlawson.logcat) to save logs.
Share only the lines relevant to the crash. Before posting publicly, remove private URLs, DNS history, tokens and device identifiers.
* **Specify which version of AdAway you're using.**
In AdAway, open **More** and select **About** to see the installed version.
* **Specify the Android version and the ROM you're using.**
You can also include any root or customization related information like _Magisk_ or _SuperSU_ version and _Xposed_ modules is installed.


### Suggesting enhancements

#### How do I submit a (good) enhancement suggestion?

Enhancement suggestions are welcome.
After refining your idea or discussing it on the [development forum](https://forum.xda-developers.com/showthread.php?t=2190753), create an issue and provide the following information:

* **Use a clear and descriptive title** for the issue to identify the suggestion.
* **Provide a step-by-step description of the suggested enhancement** in the most detailed way possible, including specific examples.
* **Describe the current behavior** and **explain which behavior you expected to see instead** and why.
* **Explain why this enhancement would be useful** to most users.

### Translating to your language

Translations are also welcome.
Moreover, they do not require a development environment, only a web browser.
So if you want to complete or edit your language support for the application, check [the translation guide](TRANSLATING.md).

### Your first code contribution

Unsure where to begin contributing?
 You can start by looking through these `good first issue` and `help wanted` issues:

* [Good first issues](https://github.com/stevesolun/AdAway/issues?q=is%3Aopen+is%3Aissue+label%3A%22good+first+issue%22)
* [Help wanted issues](https://github.com/stevesolun/AdAway/issues?q=is%3Aopen+is%3Aissue+label%3A%22help+wanted%22)

Both issue lists are sorted by total number of comments. While not perfect, the number of comments is a reasonable way of determining the impact a given change will have.

## Style guidelines

### Git commit messages

* Use the present tense ("Add feature" not "Added feature")
* Use the imperative mood ("Move cursor to..." not "Moves cursor to...")
* Limit the first line to 80 characters or less
* Reference issues and pull requests liberally after the first line

### Kotlin style guidelines

* Write Android production code in Kotlin under the module's main Kotlin source set.
* Match the surrounding code, with four spaces, explicit nullability and no tabs.
* Preserve Android component names, persisted keys and Room schema contracts.
  Check both Kotlin and Java callers when changing a shared API.
* Run targeted tests for the affected behavior. Include a device test for
  consent, lifecycle or database behavior that a host test cannot reproduce.

### Java test style guidelines
* Indentation: 4 spaces, no tabs
* Maximum line width for code and comments: 100
* Opening braces don't go on their own line
* Field names: Non-public, non-static fields start with m.
* Acronyms are words: Treat acronyms as words in names, yielding !XmlHttpRequest, getUrl(), etc.

See https://source.android.com/source/code-style.html

### XML style guidelines
* No maximum line width
* Split multiple attributes each on a new line 
* Indent using spaces with Indention size 4

## Additional notes

### `tcpdump` and `webserver` modules

#### Origin

These are historical source references, not a list of active build modules.
See the [third-party notices](THIRD_PARTY_LICENSES.md) for packaging and licensing
boundaries. The native sources were forked and modified to compile from:

* dnsmasq: https://github.com/CyanogenMod/android_external_dnsmasq
* libpcap: https://github.com/the-tcpdump-group/libpcap/tree/libpcap-1.7.4
* tcpdump: https://github.com/the-tcpdump-group/tcpdump/tree/tcpdump-4.7.4

#### Changes

Please review the following commits for the changes made to the sources above in order for them to compile in this project:

* Commit: https://github.com/AdAway/AdAway/commit/1f4ccb3cec3758757341ad90813506fc2a8fdf7b
* Commit: https://github.com/AdAway/AdAway/commit/289df896c0ac4f96bd862e8a5054f1011ec07cac
* Commit: https://github.com/AdAway/AdAway/commit/08da0745b0732b94221c0f5746160fef8126fd99
