# ![AdAway logo](app/src/main/res/mipmap-mdpi/icon.png) AdAway for Android

Block ad and tracker domains across apps with a local VPN. **No root required.**
Choose filter lists in Discover or [add your own by URL](#add-a-custom-filter-list).

**[Public beta: 13.5.16b](https://github.com/stevesolun/AdAway/releases/tag/v13.5.16b)** ·
[Installation](#installing) · [Get started](#getting-started)

> **13.5.18 is a test candidate, not a stable release.** A Galaxy ESET warning
> remains unresolved. If warned, stop and keep protections on.
> [Report a warning](#download-apk-quickest)

## Screenshots

Signed 13.5.18 candidate on Android 17. Select any image to enlarge it.

<p align="center">
  <a href="docs/screenshots/home_final.png"><img src="docs/screenshots/home_final.png" width="160" alt="Home showing active protection, rule counts and DNS settings"></a>
  <a href="docs/screenshots/catalog_final.png"><img src="docs/screenshots/catalog_final.png" width="160" alt="Discover with DNS-safe lists selected for a batch subscription"></a>
  <a href="docs/screenshots/sources_final.png"><img src="docs/screenshots/sources_final.png" width="160" alt="Sources with three enabled lists and the time since each update"></a>
  <a href="docs/screenshots/domain-checker.png"><img src="docs/screenshots/domain-checker.png" width="160" alt="Domain Checker showing which lists block doubleclick.net"></a>
</p>

<details>
<summary>Setup, a custom filter URL, tools and Hebrew right-to-left layout</summary>

<p align="center">
  <a href="docs/screenshots/welcome_final.png"><img src="docs/screenshots/welcome_final.png" width="160" alt="Local VPN selected, with Android VPN consent and privacy information"></a>
  <a href="docs/screenshots/custom-url.png"><img src="docs/screenshots/custom-url.png" width="160" alt="Add source with URL and File options and a public HTTPS list address"></a>
  <a href="docs/screenshots/more_final.png"><img src="docs/screenshots/more_final.png" width="160" alt="More with DNS Log, custom rules, settings and backup"></a>
  <a href="docs/screenshots/home-hebrew.png"><img src="docs/screenshots/home-hebrew.png" width="160" alt="Hebrew Home in right-to-left layout at 130% font size"></a>
</p>

</details>

## Getting Started

1. **Start protection.** Select **Local VPN**, tap **Start protection** and review
   Android's VPN prompt. This can replace another VPN and does not hide your IP
   address. Cancel if you need to keep your existing VPN. Wait for the default
   lists to update and check for **Protection active** on Home.
2. **Choose your filters.** In [Discover](#add-a-filter-list-from-filterlistscom),
   turn on **DNS-safe only**, check the lists you want, then tap **Subscribe selected**
   and confirm with **Subscribe**. DNS-safe refers to the list format, not the
   publisher's trustworthiness. The lists pictured above are examples, not endorsements.
3. **Have a URL?** In **Sources**, tap **+** then **Add custom source**.
   Paste a direct, public HTTPS link to a hosts or domain list and tap the
   checkmark. Choose **File** instead for a list on your device. Wait for the
   import, check Sources for errors or a pending **Apply**, then check Home.
   Adding a list does not restart a stopped VPN.
4. **Check a domain.** On Home, tap **Check a domain** to see which rule matches
   and which list supplied it. This previews your rules, not a live connection.

AdAway can only filter DNS requests that reach it. It cannot hide page elements,
separate ads from content on the same domain, or reliably block requests from
apps using their own encrypted DNS. [Supported rules and limitations](docs/filter-rule-capabilities.md)

## What's New

The 13.5.18 candidate keeps the selected category in view when you return to
Discover, shows clearer update times in Sources and preserves newer filter
checks when a startup refresh overlaps a manual check.
See the [changelog](CHANGELOG.md) for earlier releases and upgrade notes.

<details>
<summary>Documentation index</summary>

- [Features](#features) and [filter categories](#filter-categories)
- [Installation](#installing) and [how-to guides](#how-to-guides)
- [Architecture](#architecture) and [building from source](#building-from-source)
- [Permissions](#permissions) and [troubleshooting](#troubleshooting)
- [Contributing](#contributing), [license](#license) and [credits](#upstream--credits)

</details>

## Features

- **Local VPN or root:** Filter DNS requests on the device without root, or
  use a system hosts file on a rooted device. Neither mode inspects HTTPS content.
- **List management:** Search FilterLists.com by name, language or tag, manage
  [subscriptions](#add-a-filter-list-from-filterlistscom), or choose a
  [quick-start preset](#quick-start-presets). Save filter sets for later.
- **Personal rules:** [Block, allow or redirect a domain](#block--allow-a-specific-domain)
  and inspect matches in [Domain Checker](#check-if-a-domain-is-blocked).
- **Updates:** [Schedule refreshes](#schedule-automatic-updates), see which
  sources failed and [retry individual downloads](#source-update-feedback).
- **Recovery:** [Back up your sources and rules](#backup--restore) before
  switching builds. The JSON file excludes preferences, saved filter sets and schedules.

### Performance

Downloads run concurrently. AdAway checks whether a list has changed before
downloading it again when the server supports this. It imports large lists in
batches and keeps the previous working rules in use until the update succeeds.

### Safety

The built-in [messaging allowlist](app/src/main/kotlin/org/adaway/model/source/WaTgSafetyAllowlist.kt)
helps keep WhatsApp and Telegram working. Social, device and service-specific
lists can still break apps. If a site stops loading, check the matching rules
before disabling all protection.

---

## Installing

This open-source fork of [AdAway](https://github.com/AdAway/AdAway) has its own
signing key and releases. It runs on Android 8.0 and later.

### Download APK (Quickest)

**Stop if a download or security warning appears.** Keep security features on.
Do not retry a blocked installation or make an exception for AdAway.

1. Go to [**Releases**](https://github.com/stevesolun/AdAway/releases) and select
   the release or beta you intend to install.
2. Download its `AdAway_<version>.apk` asset and read its upgrade notes.
3. **Already using this fork?** Install the APK over your existing app if the signing key matches. Do not uninstall a working copy just to update it.
4. **Switching from upstream or a differently signed build?** Android cannot install this APK over it. Before uninstalling, export the rules and sources you want to keep to a file outside the app. Uninstalling removes app data. The JSON backup does not include preferences.
5. Only proceed if you trust the source and your device permits the installation. For a new installation, choose **Local VPN** and tap **Start protection**. Use **More → Backup & Restore** to restore a compatible backup, then update the sources.

To investigate a warning, check the version and the SHA-256
of the file against the release. A matching checksum identifies the file; it
does not establish that the file is safe. A blocked link and a detection on an
APK are different issues. Include the release URL, warning source and detection
name, when available, in a [report](https://github.com/stevesolun/AdAway/issues).
For ESET Mobile Security, check the existing [Activity Log](https://help.eset.com/ems/12/en-US/activity_log.html)
under Risk or Warning. Note whether it names Antivirus or Anti-Phishing.
Do not post the full log, DNS history, backup or device identifiers.

### Requirements

- Android 8.0 (API 26) or later
- Root mode: rooted device with `su` binary
- VPN mode: no root needed

> **Note**: CI debug artifacts are signed with a debug key. Tagged GitHub
> releases must be production-signed and pass APK hash, package, version, and
> signing-certificate verification before upload. Android prevents updating over
> the official AdAway when signing keys differ. Follow the backup steps above before switching.

For this fork's prior beta signing compatibility, follow the
[changelog's upgrade notes](CHANGELOG.md). The in-app updater reports download,
verification, and installer progress separately; opening the installer does not
confirm installation. Use **Retry update** for an interrupted download or installation
only if there was no security warning. Use **Check again** when a check fails or update authorization
has expired.

Update checks default to stable releases. Until this fork publishes a signed
stable manifest, a stable-only check can report **Unable to check for updates**.
The **Include beta releases** preference under **More > Preferences > Automatic
updates** is optional. It does not authorize unsigned updates or downgrades.

---

## Architecture

### Module Structure

```
AdAway/
|-- app/                    # Android application
|-- sentrystub/             # Sentry stub for release builds
`-- tcpdump/                # Source-only native packet-capture history; not packaged
```

Current Gradle builds include `:app` and `:sentrystub`; tcpdump is source-only for APK
purposes, and the historical local webserver is absent from the current build. The runtime
critical path is the Android app database, parser, root hosts writer, and VPN DNS proxy.

### App Source Layout

The Android application and release stubs are written in Kotlin. Room uses KSP
for code generation. Tests include both Kotlin and Java, and JDK 21 is required
for the build. Native sources and third-party dependencies are separate.

```
app/src/main/kotlin/org/adaway/
├── broadcast/
│   ├── BootReceiver.kt            # Restart protection on reboot
│   ├── UpdateReceiver.kt          # Trigger source updates externally
│   └── Command.kt                 # Broadcast command enum
├── db/
│   ├── dao/                       # HostsSourceDao, HostListItemDao, HostEntryDao
│   ├── entity/                    # Persisted source and rule entities
│   └── AppDatabase.kt             # Room database and registered migrations
├── model/
│   ├── source/
│   │   ├── SourceModel.kt             # Download → Parse → Insert pipeline
│   │   ├── SourceLoader.kt            # Parser (hosts/domains/adblock formats)
│   │   ├── FilterListCatalog.kt       # Curated lists and preset membership
│   │   └── FilterListCategory.kt      # Category enum (ADS/PRIVACY/MALWARE/…)
│   ├── adblocking/                # Root/VPN switching logic
│   ├── backup/                    # Backup/restore (JSON format)
│   ├── git/                       # GitHub/GitLab/Gist source types
│   └── update/                    # APK self-update check
├── ui/
│   ├── home/                      # HomeActivity (nav shell) + HomeFragment + ViewModel
│   ├── discover/                  # FilterLists.com browser + catalog presets
│   ├── more/                      # Tools & settings navigation
│   ├── onboarding/                # First-run single-screen wizard
│   ├── lists/                     # Custom blocked/allowed/redirected rules
│   ├── hosts/                     # Filter sources, FilterSetStore presets + scheduling
│   ├── prefs/                     # Preferences screens
│   ├── adware/                    # Installed app adware scanner
│   ├── log/                       # Real-time DNS query log
│   └── domainchecker/             # Manual domain lookup tool
├── util/
│   └── AppExecutors.kt            # diskIO / networkIO / mainThread pools
└── vpn/                           # Local VPN + DNS proxy (non-root mode)
    ├── dns/                       # DnsPacketProxy, DnsQuery, DnsQueryQueue
    └── worker/                    # VpnWorker, watchdog, throttler
```

### Threading Model

```
diskIO()     → Serial disk and database work
networkIO()  → General HTTP jobs
checkIO()    → Source freshness checks
downloadIO() → Filter downloads
parseCompute() → Filter parsing
mainThread() → Android main looper — UI updates only
WorkManager  → Long-running background jobs (subscribe-all, scheduled updates)
```

Keep expensive work off the main thread. Use the dedicated source pipeline pools for
parallel fetch and parse work, with one database writer.

### Database Schema

[`AppDatabase`](app/src/main/kotlin/org/adaway/db/AppDatabase.kt) declares the
current Room version, entities, and registered migration chain. The generated
[Room schema exports](app/schemas/org.adaway.db.AppDatabase) own the table and
column definitions. Source-update generation and conditional HTTP handling live
in [`SourceModel`](app/src/main/kotlin/org/adaway/model/source/SourceModel.kt).

## Filter Categories

| Category | Description |
|----------|-------------|
| **ADS** | Advertisement domains |
| **MALWARE** | Malware, phishing, ransomware domains |
| **YOUTUBE** | YouTube-related domains; does not guarantee removal of in-stream ads |
| **PRIVACY** | Tracking and analytics domains |
| **CRYPTO** | Browser-based cryptocurrency mining domains |
| **ANNOYANCES** | Annoyance-related domains; does not hide cookie banners or overlays |
| **REGIONAL** | Region-specific ad networks |
| **SERVICE** | In-app ad domains (Spotify, etc.) — may break those apps |
| **SOCIAL** | Social media trackers — **may break Facebook/Instagram/WhatsApp** |
| **DEVICE** | OEM telemetry (Samsung/Xiaomi) — **may break OEM features** |
| **USER** | Your personal blocked/allowed/redirected rules |
| **FILTERLISTS** | Lists imported from the FilterLists.com directory |
| **CUSTOM** | Custom sources added by URL or from a local file |

Categories describe list topics, not a guarantee of compatibility or safety.
See the [filter rule capability matrix](docs/filter-rule-capabilities.md) for
supported DNS rules and the limits of browser filter lists.

### Quick-Start Presets

**Safe**, **Balanced**, and **Aggressive** add or re-enable curated lists without
clearing your other subscriptions. They select individual lists, not entire
categories. Default feeds and exact preset membership are defined in
[`FilterListCatalog`](app/src/main/kotlin/org/adaway/model/source/FilterListCatalog.kt).

---

## Building from Source

### Prerequisites

| Tool | Required Version |
|------|-----------------|
| Android Studio | Optional; command-line builds use the Gradle wrapper |
| Android SDK | API 36 |
| Android Build Tools | 36.0.0 |
| Android NDK | **27.2.12479018** (project pin) |
| JDK | 21 |
| Git | Any recent version |

### Clone and Build

```bash
git clone https://github.com/stevesolun/AdAway.git
cd AdAway

# Debug build (for development + testing)
./gradlew assembleDebug

# Direct-download release build
./gradlew :app:assembleDirectRelease --dependency-verification=strict

# Run unit tests
./gradlew testDebugUnitTest

# Optional public GitHub, Gist and GitLab metadata checks (requires network)
ADAWAY_LIVE_GIT_TESTS=true ./gradlew :app:testDebugUnitTest --rerun --tests org.adaway.model.git.GitHostsSourceTest

# Install directly to connected device or emulator
./gradlew installDebug
```

**Output APKs:**
- Debug: `app/build/outputs/apk/debug/app-debug.apk`
- Direct release: `app/build/outputs/apk/directRelease/app-directRelease.apk`

### UX Matrix Review Packet

For a **debug check**, select a disposable emulator and explicitly authorize
capture. The runner reinstalls test packages and erases AdAway app data on that
emulator; physical devices are refused. Replace the example serial with your
emulator's serial. Existing font and locale settings are restored afterward.

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\run-ux-matrix.ps1 `
  -DeviceSerial emulator-5554 -AllowDestructiveCapture `
  -OutputDir app\build\reports\ux-matrix
```

The runner covers English at baseline and 1.3/1.6 font scales, plus Hebrew RTL at 1.3/1.6.
It checks the rendered locale, layout direction and font scale on each screen in VPN mode.
It pulls screenshots for the key app shells and writes
`app/build/reports/ux-matrix/ux-matrix-review.md`, a checklist packet for manual
review of clipping, overlap, touch targets, RTL anchoring, action clearance, and the
AdAway bird brand signal. The packet includes `Source commit`, binding the
screenshots and checklist to the source revision that generated them.

For **release review**, use the checkout for the signed tag and a fresh
disposable emulator with the verified, unchanged APK already installed.
Do not use the debug command above. Use a new output directory:

```powershell
pwsh -NoProfile -File ./scripts/run-ux-matrix.ps1 `
  -DeviceSerial emulator-5554 -ReleaseApk $verifiedApk `
  -OutputDir ./app/build/reports/release-ux
```

Set `$verifiedApk` to the file from the verified release bundle. This mode
does not install anything, clear data, or change settings. It checks the
emulator session, installed APK hash and foreground app before and after
each capture. Do not restart the emulator during the review. On a
test profile without private data, navigate to the requested screen, set
and check the language and text size, then type `y`. Capture all five
onboarding variants before continuing with Local VPN. Stop on any security
warning. Review the full images locally; only the packet goes to CI.
Use the release directory in both paths below for this review.

After the reviewer marks every checklist item in `ux-matrix-review.md` as
complete, verify the sign-off packet and write a durable report:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-ux-signoff.ps1 `
  -ReviewPacket app\build\reports\ux-matrix\ux-matrix-review.md `
  -Reviewer "<name>" `
  -ReportPath app\build\reports\ux-matrix\ux-signoff-report.md
```

For CI-backed UX sign-off, run the manual
`.github/workflows/verify-ux-signoff.yml` workflow with `review_packet_base64`,
the base64-encoded checked `ux-matrix-review.md`, and the reviewer identity.
Successful runs upload a `ux-signoff-report` artifact with the current source
commit and the checked packet's source commit; stale packets from another
source revision are rejected.

For release smoke, first download all six published assets into one directory:
`AdAway_<version>.apk`, its `.sha256`, `manifest.json`, its `.sha256`,
`adaway.cdx.json`, and its `.sha256`. Use JDK 21, PowerShell, GitHub CLI with
read access, and Android build-tools 36.0.0 via `ANDROID_HOME` or
`ANDROID_SDK_ROOT`. Supply the trusted manifest public key and release certificate
pin independently of the downloaded metadata. See `RELEASING.md` for download commands.

```powershell
$Version = "<version>"
$Tag = "v$Version"
$Apk = "release-artifacts\AdAway_$Version.apk"
.\scripts\run-release-smoke.ps1 `
  -ApkPath $Apk -ReleaseTag $Tag `
  -ExpectedCertSha256 "<trusted-release-certificate-sha256>" `
  -PublicKeyBase64 "$env:UPDATE_MANIFEST_PUBLIC_KEY_BASE64" `
  -VerifyOnly -ReportPath release-smoke\identity-only-report.md
# On the intended physical device; this installs/updates the app and launches it:
.\scripts\run-release-smoke.ps1 `
  -ApkPath $Apk -ReleaseTag $Tag `
  -ExpectedCertSha256 "<trusted-release-certificate-sha256>" `
  -PublicKeyBase64 "$env:UPDATE_MANIFEST_PUBLIC_KEY_BASE64" `
  -DeviceSerial "<physical-device-serial>" `
  -ReportPath release-smoke\release-smoke-report.md
```

Both modes verify actual APK identity, authenticated metadata and all six
attestations before device access; `-VerifyOnly` is not an offline or metadata-only
bypass and does not satisfy the physical smoke gate. For renewed metadata, add
both `-MetadataSourceCommit "<40-hex-refresh-workflow-commit>"` and
`-MetadataSourceRef "refs/heads/<refresh-branch>"` to each command, using the exact
refresh run identity. Unknown or mismatched provenance fails closed.

After release artifact verification, physical release smoke, UX sign-off, and
license-boundary checks have all produced reports, aggregate them into one final
readiness report:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-release-readiness.ps1 `
  -ReleaseArtifactReport release-artifacts\verification-report.md `
  -PhysicalSmokeReport release-smoke\release-smoke-report.md `
  -UxSignOffReport app\build\reports\ux-matrix\ux-signoff-report.md `
  -UxReviewPacket app\build\reports\ux-matrix\ux-matrix-review.md `
  -LicenseBoundaryReport app\build\reports\license-boundary\license-boundary-report.md `
  -ReportPath release-readiness-report.md
```

The readiness verifier requires all proof reports to describe the same source commit
as the artifact: artifact/smoke `Artifact source commit` must match UX/license
`Source commit`. See the [release identity requirements](RELEASING.md#stable-releases)
for the separate verifier tooling identity.
It also requires the artifact verifier and physical smoke report to
describe the same release tag, APK name, APK SHA-256, and signing certificate
digest; do not combine proof reports from different release attempts. The
release artifact report must come from `verify-release-artifacts` and include
`Artifact source commit`, `Artifact source ref`, `Artifact source workflow`,
`Artifact provenance: verified`, `Tooling source commit`, `APK identity: verified`,
`Checksum verification: passed`, `Manifest signature: passed`,
`Manifest payload: passed`, and a checked `Expected certificate SHA-256`.
The physical smoke report must come from `run-release-smoke.ps1` in
physical-device mode and include `Release tag`, `Package`,
`Signer certificate check: True`, `Signer certificate SHA-256`,
`Device serial SHA-256`, `Launch pid observed`, and the same explicit artifact
provenance and APK identity fields. Old `Source commit`-only artifact/smoke reports
are rejected. Metadata refresh provenance is recorded separately from APK provenance.
Use the tagged release artifact license-boundary report for
`-LicenseBoundaryReport`; it must show `Strict artifacts: true` with the same APK and SBOM
artifact names from the release artifact verification report, not the regular CI source-only
license-boundary report.
The UX sign-off report must come from `verify-ux-signoff.ps1` and include a
reviewer, review packet, `Source commit`, `Review packet source commit`, `APK SHA-256`,
`Review packet SHA-256`, checked item count, `Unchecked items: 0`, and
`Issues: 0`; do not use hand-written pass markers.
Final readiness requires `-UxReviewPacket`. It rechecks all 45 items, verifies
the packet's source revision and APK digest against the artifact, and requires the same
review packet name, the same review packet hash and the same results as the
sign-off report.
The generated `release-readiness-report.md` repeats the release tag, APK, APK
SHA-256, SBOM, artifact source commit, and UX review packet hash, then records
`Release artifact report SHA-256`, `Physical smoke report SHA-256`,
`UX sign-off report SHA-256`, and `License boundary report SHA-256` so the final
summary is tied to the exact proof reports it consumed.

For CI-backed final aggregation, run the manual
`.github/workflows/verify-release-readiness.yml` workflow after the
artifact verifier, physical release smoke, UX sign-off, and release
license-boundary reports exist. Provide the run IDs for
`release-artifact-verification-report`, `physical-release-smoke-report`, and
`release-license-boundary-reports`, plus `ux_signoff_run_id`, the run that
uploaded the generated `ux-signoff-report` and checked `ux-matrix-review.md`.
Successful runs upload a `release-readiness-report` artifact.
For a stable candidate, use the [staged bundle](RELEASING.md#stable-releases)
for verification and physical smoke before publishing. Beta tags are public
prereleases and do not count as stable sign-off.

### Production Signing

Follow the [release signing requirements](RELEASING.md#4-building-release-apk)
for local production builds, trust inputs, and debug/release signing isolation.

### CI/CD — Automatic Releases

Follow the [release publication procedure](RELEASING.md#stable-releases),
including the protected pull request, required checks, signed tag, repository
secrets, and artifact verification. Beta releases use the same protected path;
see the [beta release scope](RELEASING.md#beta-releases).

After the protected PR and required checks complete, use `git tag -s v<version>`
and `git verify-tag v<version>` as described in the publication procedure.
The release workflow verifies the tag with `RELEASE_TAG_PUBLIC_KEY_BASE64`,
builds `:app:assembleDirectRelease`, and attests the APK, manifest, SBOM, and
their `.sha256` checksum sidecars.

Stable tags stage a candidate; they do not publish a release. Before promotion,
run the [artifact verifier](.github/workflows/verify-release-artifacts.yml), which uploads
`release-artifact-verification-report`, and the
[physical release smoke](.github/workflows/physical-release-smoke.yml), which
uploads `physical-release-smoke-report`. Full smoke requires an attached physical device
on a self-hosted runner labeled `android-device`. Follow [RELEASING.md](RELEASING.md)
for the inputs, human review and final readiness checks. Verify the published
assets again after release.

### Key Dependencies

| Library | Version | Purpose |
|---------|---------|---------|
| OkHttp | 5.4.0 | HTTP downloads and update checks |
| Timber | 5.0.1 | Logging (no-op in release) |
| libsu | 6.0.0 | Root shell access |
| pcap4j | 1.8.2 | VPN packet capture/processing |
| dnsjava | 3.6.5 | DNS packet parsing |
| Guava | 33.6.0-android | Utilities |

## How-To Guides

### Set Up Protection (First Time)

1. Open the app — the onboarding screen appears.
2. Auto-detection checks root availability. If root is unavailable, VPN mode is pre-selected; rooted devices can choose Root mode or VPN mode.
3. Tap **Start protection**. Android may ask for permission to create a VPN.
   AdAway filters DNS on your device. This can replace another active VPN;
   it does not hide your IP address. Cancel if you need to keep your existing VPN.
4. On Home, enabled filters that have never downloaded start downloading automatically,
   including the seeded defaults. Existing custom lists and disabled selections are preserved.
5. Wait for the download and apply to finish before relying on filter protection.
   If setup fails, use **Update** on Home to try again; reopening the app does not retry setup.

In VPN mode, Home distinguishes **Protection active** from an enabled VPN that is
waiting for a network, disconnected, or has no blocking rules loaded. Check the
**Leak resistance** details for DNS paths or excluded apps that may bypass filtering.
The session counter counts blocked DNS requests, not the number of ads or
unique domains. It works with DNS history off and resets when protection stops.
Use **Check a domain** to look up a rule.

After an app update, reopen Home. If Android stopped the VPN, use the
**Ad blocking** switch to resume and check for **Protection active**.

### Add a Filter List from FilterLists.com

1. Tap the **Discover** tab.
2. Use the search box or filter by tag / language.
3. Use the switch on the row to subscribe. Tapping the row itself opens the
   source editor or a compatibility explanation; Back leaves the selection unchanged.
4. After subscribing, the list is enabled and downloading starts automatically.
   See [Source Update Feedback](#source-update-feedback).

For a batch, turn on **DNS-safe only**, check the rows you want, tap
**Subscribe selected**, then confirm with **Subscribe**. Tap the selection
count to clear the checkmarks. **Show subscribed** filters the directory
without removing anything. To remove one subscription, turn off its switch
and confirm with **Remove**. To remove several, check them and choose
**Unsubscribe selected**, then confirm.

Bulk subscribe processes DNS-safe formats by default. Use
an individual switch to opt into domain extraction from a mixed-format list.
Selecting a row is not itself a subscription. A browser-only list may have
no DNS-compatible rules; choosing it cannot make those rules work at the domain level.
Checked rows, search text, tag, language and switches survive switching tabs
and returning, including during a bulk update.
Changing the search or filters can remove checks for hidden rows.
After removal, **Show subscribed** reflects the saved sources before the rule
rebuild finishes. **Last subscription** describes the previous addition,
not how many sources are currently subscribed.

### Apply a Quick-Start Preset

1. Tap the **Discover** tab.
2. Tap **Safe**, **Balanced**, or **Aggressive**.
3. A snackbar reports added lists, existing lists needing an update, or that the
   preset is already subscribed.
4. Added or re-enabled lists update automatically, as do selected lists with a
   known newer revision, no downloaded rules, or a previous download error.
   See [Source Update Feedback](#source-update-feedback).

### Add a Custom Filter List

1. Open the **Sources** tab.
2. Tap **+** in the toolbar, then **Add custom source**.
3. Enter the public HTTPS URL of a DNS-compatible filter; the name is optional.
4. Save with the toolbar checkmark. The enabled source downloads automatically.
   See [Source Update Feedback](#source-update-feedback).

The region or publisher does not matter; see the
[filter rule capability matrix](docs/filter-rule-capabilities.md) for supported syntax
and DNS limitations. To use a local list, choose **File** in the editor and select
it with Android's picker. AdAway keeps lasting read access only when you save;
discarding the draft leaves existing file permissions unchanged. Saving an enabled
file source queues a local import, even offline. To restore access, pick the
document again and save; this does not refresh unrelated URL subscriptions.
Remote refreshes require a direct public HTTPS route. AdAway does not fetch
private network addresses or silently bypass a required system proxy.

### Source Update Feedback

**Sources → ⋮ → Check updates** checks source freshness without importing rules
or applying protection. It shows whether updates are available, no update was
found, or the check failed (including when offline). The status survives rotation
and leaving or reopening Sources while the app process remains alive. Repeated
taps share an in-progress check. Once it finishes, **Close** dismisses the result
without dismissing a pending **Apply**; use **Check updates** again to retry.

A fully successful refresh of all enabled sources that includes a network source
also clears the offline check warning that existed when the refresh began, even
if the server reports that its rules are unchanged. Failed or canceled refreshes,
file-only refreshes, and per-source **Update** actions do not clear it. A newer check's
feedback and pending **Apply** changes remain independent.

In VPN mode, automatic refreshes, including scheduled updates and downloads after
subscribing or saving a source, refresh the rules without turning an off VPN on. Home reports
**Filter rules updated** when a background refresh succeeds, even if protection is
off. Returning to Home does not request VPN consent or enable protection. To enable
it, use the protection switch and approve Android's consent dialog when requested;
canceling the dialog cancels the enable request.

In Discover, Custom Rules and DNS Log, **Apply** reports **VPN start requested**
if Android accepts the request before the tunnel is established. Check Home to
see whether protection is on. If no blocking method is configured, Apply reports
**Protection method: not configured**.

A successful import or **Update all** clears the Sources **Apply** prompt only for
the selection actually imported and, in VPN mode, after AdAway's tunnel is
established. A completed download can leave **Apply** pending while the VPN is off
or starting; a matching download is acknowledged once the tunnel is established.
Selection or URL changes made during or after a download stay pending if they were
not included in the completed import. Download metadata alone does not bring the
prompt back, and updating one source does not acknowledge pending changes to other
sources. If a Sources update/apply fails, its failure message keeps an **Apply**
action that retries the same operation. If Android needs VPN approval instead,
use **Home** and turn on protection there. That action does not repeat a
completed download.
When another update already owns the operation, Sources reports that it is busy
instead of reporting a download failure.

Closing AdAway or removing its task does not clear **Apply** for a checked source
whose rules have not been imported, including selections made through a saved
filter set. Reopening an already-applied selection does not create a new prompt.

When Home reports a failed source download, tap **Sources** to inspect each source's
error, correct or disable the failing source, then apply again. A source failure does
not necessarily mean the device is offline. See the [changelog](CHANGELOG.md) for
retired-feed upgrade notes. Local file sources can be checked and refreshed offline.

Home counts enabled external sources that have never downloaded as **outdated**.
A successfully downloaded empty list can be up to date; disabled sources and custom
user rules are excluded from both freshness totals.

### Block / Allow a Specific Domain

1. Go to **More → Custom Rules**.
2. Select **Blocked** or **Allowed**, tap **+** in the toolbar, and enter the domain.
3. Tap **Add**, then **Apply** in the configuration prompt to activate the rule.

### Use a Domain List File

To load a file containing domains, follow [Add a Custom Filter List](#add-a-custom-filter-list).

### View DNS Query Log (VPN mode only)

1. Go to **More → DNS Log**.
2. Tap **Record**, browse or use apps, then return or swipe to refresh the queries.
3. Use a row's **Block**, **Allow**, or **Redirect** icon to add a custom rule,
   then tap **Apply**. Tapping the hostname opens it in your browser.

The highlighted icon reflects the current active rule, not the outcome when the
query was recorded. A highlighted icon can remove only your own exact rule of
that type; inherited rules from a source or a broader rule are read-only here.

### Schedule Automatic Updates

1. Open **Sources → ⋮ → Manage schedules**.
2. Choose **Edit global schedule**, **Edit filter set schedule**, or
   **Edit source schedule**. The global schedule refreshes all enabled sources;
   the other schedules refresh only their enabled sources.
3. Choose **Daily** (time), **Weekly** (day and time), or **Off**. An existing
   schedule opens with its saved choices. Cancel leaves it unchanged; confirm the
   final time to save an edit.

Updates run in the background when due and Android permits the work, subject to
network and storage constraints and the **Sync on unmetered network only**
preference. Changing the network limit updates both the periodic source check
and scheduled lists without enabling a disabled schedule. The selected time
is not an exact alarm.

Renaming a saved set keeps its schedule history. Deleting it and creating a
different set with the same name does not restore that history. If you replace a URL schedule
while its download is running, that download does not count as the first run
of the replacement schedule.

### Check If a Domain Is Blocked

1. Open **More → Domain Checker** or tap **Check a domain** on Home.
2. Enter a domain or an HTTP/HTTPS URL without login details. AdAway checks
   the hostname, not the URL path or port.
3. Tap **Check**. A **Block rule**, **Redirected** or **Allowed** result lists
   matching rules and sources. **No matching rule** means none of the current
   rules decides the result for that hostname.

This is a preview, not a live connection test. With protection active, the
new rules apply to DNS queries that reach AdAway. Apps may keep using cached
answers or existing connections.

Redirects take priority over allow rules. Domain Checker shows the destination
and identifies matching rules that lost priority. **Redirect rejected** means
the VPN cannot use that destination. It would return a DNS failure instead of
forwarding the request. Edit the redirect to use a public IP, remove it, or
disable its source.

**Remove Allow Rule** is offered only for your exact allow rule on the checked
domain. It preserves downloaded rules and broader wildcard or suffix allows, so
the domain can remain allowed after removal. **Block it** is offered for
**No matching rule**, not for domains already allowed by a filter.
Likewise, **Delete Rule** is available only for your exact block or redirect;
broader suffix rules remain intact.

### Backup & Restore

1. **More → Backup & Restore**.
2. **Backup** — exports filter sources and custom rules as JSON; app preferences,
   saved filter sets, and schedules are not included.
3. **Restore** — imports from a backup file. If another operation is in progress,
   wait for it to finish, then select **Restore** again.

Restoring a source with the same URL updates its configuration while retaining its
identity. Download newly restored sources or sources whose rule format changed, then
apply. When a restored file source no longer has read permission, Sources asks you
to choose the file again. Open its editor, choose the file with Android's picker,
and save to grant access again. Renaming the source alone does not require that grant.

Android's system backup, when enabled and available, also includes app preferences,
saved filter sets, and global and per-source schedules. After Android restores that
backup, AdAway reconciles the restored schedules with its background worker.
Changing a saved set or schedule requests a future backup; Android decides
when to run it. Confirming an unchanged schedule does not reset its last run.
The pending-Apply reminder stays on this device: its checkpoint stores no source
URLs and is excluded from Android backup and device transfer.

### Force English Locale

Some Android versions override language settings. To lock AdAway in English:
1. **More → Preferences → General → Force English**.
2. The app switches its interface to English. Turn the setting off to follow the system language again.

---

## FilterLists.com API

The Discover tab integrates the FilterLists.com public API:

| Endpoint | Used for |
|----------|----------|
| `GET /lists` | Browse all filter lists (with tagIds, languageIds, syntax) |
| `GET /tags` | Tag chip labels (41 tags, cached 24h in SharedPreferences) |
| `GET /languages` | Language spinner (81 languages, cached 24h) |
| `GET /lists/{id}` | Subscription URL for a specific list |

Responses are cached with a 24-hour TTL. No API key required.

---

## Permissions

| Permission | Purpose |
|------------|---------|
| `INTERNET` | Download filter lists, query FilterLists.com, and check updates |
| `RECEIVE_BOOT_COMPLETED` | Restart VPN / hosts protection on device reboot |
| `FOREGROUND_SERVICE` | Background subscribe-all worker notification |
| `POST_NOTIFICATIONS` | Update completion notifications (Android 13+) |
| `REQUEST_INSTALL_PACKAGES` | Direct APK builds only: request Android's installer for a verified update. Not required for DNS filtering. |
| `REQUEST_DELETE_PACKAGES` | Adware scanner: open Android's uninstall confirmation for an app you select. |
| Launcher package visibility query | Adware scanner — list launchable installed apps |
| `BIND_VPN_SERVICE` | Local VPN mode (non-root) |

Root mode additionally requires `su` access to write `/etc/hosts`.

---

## Troubleshooting

| Symptom | Fix |
|---------|-----|
| Ads not blocked | Tap **Update** on Home to refresh filter lists |
| VPN disconnects randomly | Check **More → Preferences → VPN** settings |
| WhatsApp stops working | Keep the built-in WaTg safety allowlist enabled; if a custom source still breaks messaging, use **Domain Checker** or **DNS Log** to add a targeted allow rule |
| Samsung Pay / OEM feature broken | Disable the **DEVICE** category |
| Filter list not updating | Follow [Source Update Feedback](#source-update-feedback) to inspect and retry the failed source |
| App crashes on subscribe | Reopen the app and retry; report repeated failures through [this fork's issues](https://github.com/stevesolun/AdAway/issues) |
| Can't install over official AdAway | Different signing key. Follow the [backup and installation steps](#download-apk-quickest) before removing anything. |
| Download or installation blocked | Stop and check the warning source. See [installation safety](#download-apk-quickest). |
| Domain Checker result is unexpected | See [Check If a Domain Is Blocked](#check-if-a-domain-is-blocked) for result meanings and allow-rule controls |
| Some text stays in English | Turning off **Force English** follows your system language; strings without a translation still use English. |

---

## Contributing

- Bug reports: [this fork's issues](https://github.com/stevesolun/AdAway/issues)
- PRs welcome — keep commits atomic, present tense, explain *why* not *what*

See [CONTRIBUTING.md](CONTRIBUTING.md#style-guidelines) for code style and
[`app/build.gradle`](app/build.gradle) for the Kotlin build and JVM compatibility settings.

**Threading rules (mandatory):**
- DB operations: `AppExecutors.getInstance().diskIO()`
- HTTP calls: `AppExecutors.getInstance().networkIO()` or the dedicated source pools
- UI: `AppExecutors.getInstance().mainThread()`
- Never call `AppExecutors.getInstance()` in a `static final` field initializer

**DB migrations:** Preserve existing user data when changing the
[database schema](#database-schema). Add the migration in
[`Migrations`](app/src/main/kotlin/org/adaway/db/Migrations.kt), register it in
`AppDatabase`, and cover it with
[`MigrationTest`](app/src/androidTest/java/org/adaway/db/MigrationTest.java).

---

## License

MIT relicensing is tracked as a future option only. The distributed app remains GPLv3+
until GPL-derived app/VPN code, assets, and third-party notice boundaries are cleared and
verified; see [docs/mit-relicensing-plan.md](docs/mit-relicensing-plan.md).

[GPL v3](/LICENSE.md) — same as the upstream AdAway project.

---

## Upstream & Credits

This is a fork of [AdAway/AdAway](https://github.com/AdAway/AdAway). All credit to the original AdAway team and contributors.

Crafted with love by Steve Solun · Forked from AdAway
