# Galaxy download and local VPN review, 2026-12-12

**Decision: no stable sign-off.** The reported Galaxy S25 Ultra interruption
is still open (S25-AV-001). No detection name, URL verdict, or file hash from
the phone is known. It is not possible to attribute it to a particular
permission, a malicious file, or a false positive from this report alone.
Keep protection enabled. [ESET distinguishes file reports from website
reports](https://support.eset.com/en/kb141-submit-a-virus-website-or-potential-false-positive-sample-to-the-eset-lab?viewlocale=en_US).
No vendor verdict was requested or obtained.

## What was checked

- [Merged source](https://github.com/stevesolun/AdAway/pull/33) and
  [hosted verification](https://github.com/stevesolun/AdAway/actions/runs/46920294370):
  `fee67539f19080b3c37577fe7f15d57f7b9c6787`.
- Downloaded the six public [13.5.12b assets](https://github.com/stevesolun/AdAway/releases/tag/v13.5.12b)
  again. Ran `scripts/verify-release-artifacts.sh` with attestation checks,
  separate refresh provenance (master, same commit), pinned certificate and
  signed metadata. Six verified assets; manifest expiry 2026-12-22 UTC.
  The local December 2 build in [ship12](ship12-release.md) is not the
  published binary.
- Public APK, existing Mac download, Chrome download on Android 16 and
  installed Android 16 base APK all had SHA-256
  `ef9f18003d9d88b05819f3d4035e60b1e4c39b4bfdfce92f5d76a844205f7a24`.
- New local **test build only**, `AdAway_13.5.13b.apk`, code 130513:
  `614af0d40768834498431327d7ad9db1b7a8fe99f644c6e955df191042d8f27d`.
  Verified the installed bytes on both Android 15 and 16. The local signed
  beta manifest, checksums, SBOM and strict APK/license checks passed. The
  source archive check referred to the base commit, not hosted provenance for
  the changes. There is no public tag or release attestation for this build.
- Both APKs are non-debuggable `org.adaway`, signer SHA-256
  `9bf3a40102638ed9271f4dea6225a2d66e5d2c5f3e5204cc125376288f7f9595`.
  This establishes identity, not safety.

## ESET comparison

Disposable Android 15 and 16 emulators, ESET Mobile Security free 12.1.4.0,
detection modules 34313. Android 15 displayed "No threats found" explicitly
for AdAway on 12b, the 13b APK in Downloads, and AdAway after upgrade. For
the 13b file and upgrade both optional unsafe/unwanted application categories
were enabled with in-depth scanning. Android 16 on 12b also reported no
threats in device scans with the file, installed app and subsequent Chrome
download present. Those very short device scans are not per-file verdicts.
Chrome reached the GitHub asset. Android's separate installer permission
prompt was cancelled; emulator installs used Android development tools.
This did not test Samsung firmware, the phone's download route or ESET's
paid web filtering. Do not bypass any warning.

A separate Android 15 emulator with detection module 34314 repeated the test
with a fresh GitHub download on December 12. SHA-256 on the host and the copy
in Downloads both matched the public 12b digest above. With real-time Downloads
protection, potentially unwanted and potentially unsafe application detection
enabled, ESET displayed "No threats found" for `AdAway_13.5.12b.apk` by name.
The separate in-depth scan reported 581 files and no threats. The file-specific
message is the stronger evidence. This is not a Samsung or website verdict.
Local evidence: `upgrade/scan35-max-confirmed.png`, `upgrade/scan35-max-scanA.png`
and `upgrade/scan35-deviceA.png` under the December 12 audit reports.

## Signed walkthrough

- Android 15 upgrade, 12b to 13b: same app ID and first install time, all
  three default subscriptions, 87.7k blocked and 75 allowed retained.
  Protection correctly displayed off after replacement; one tap resumed it.
  Safe preset feedback stayed above the tabs. Saved Travel Pack and selected
  Apply; its preview correctly found no differences.
- Supplied a non-catalog URL that returned HTTP 404. The row showed the
  download error and Apply offered a retry. Edited the same entry to
  `https://raw.githubusercontent.com/StevenBlack/hosts/master/alternates/fakenews-only/hosts`
  and retried. Four sources current, about 89.9k blocked; no stale error.
  Chrome rendered the Ynet front page and KSP up to its cookie choice.
  No claim about removal of every ad or interaction beyond that prompt.
- Android 16 fresh install: choosing VPN alone did not ask for consent.
  Start opened Android consent, cancellation left protection off, and
  choosing VPN then Start again allowed a normal grant. The app reported
  rules pending during import and became active with 87.7k blocked.
- With the VPN on, both DoubleClick names (`doubleclick.net` and
  `ad.doubleclick.net`) stopped resolving while `example.org` resolved.
  Both names resolved after switching protection off on Android 15; the
  Android 16 off control was `doubleclick.net`. These are DNS checks.

## Regression evidence

The permission, navigation and signer changes are independent fixes, **not**
a diagnosis of the warning. The old updater accepted overlapping certificate
sets. Test cases now require the sole current signer on both sides to be the
configured pin. The live DownloadManager negative test delivered one
completion for deliberately mismatched content and never invoked install.

The previous debug baseline had 760 passes / 25 skips / 17 failures on
Android 15 and 773 / 25 / 4 on Android 16. These were preset and menu
controls, not 21 app defects. The first revised Android 15 run was 776 /
25 / 1 (rotation in the file-picker fixture). The first Android 16 session
lost its adb connection at test 468; it also exposed a keyboard dismissal
race. Neither is counted as a clean suite. A second rotation issue appeared
in focused repeats. After waiting for the actual transitions and checking
the current activity, all five dismissal and picker cases passed four
consecutive times on 15 and three on 16. The sharded Android 15 run also
exposed an intermittent Discover recovery precondition. The fixture now
enters the normal Discover tab instead of replacing its internal fragment.
That change alone did not prevent the timeout in the second shard. The
preceding preset fixture now seeds a local directory and clears it after use,
avoiding a background download into the recovery fixture's cache. The
previously failing check passed in order on a fresh Android 15 guest.

Running the rules search test immediately before the VPN Log test reproduced
a false allow result (S25-QA-004). The test replaced the Room singleton but
left the blocker connected to the temporary database. Clearing that model
when swapping in either direction fixed the pair (1 failure to 2 passes)
and the 23-test group (3 failures to 23 passes). No production DNS behavior
was changed for this fixture.

JVM: 783 passed, 3 skipped; debug lint: 0 errors and 33 warnings. Focused
Android 14 onboarding and preset checks: 11 passed. Android 16 supplemental
debug runs: 20 passes and 1 offline-only skip in the live VPN, updater,
preferences and notification group. The offline notification case passed
separately in airplane mode. Three callback/exclusion checks and the
two-application live routing test passed. These overlap the default suite;
do not add them to its total.

The complete Android 16 debug rerun on the candidate app had 777 passes,
25 skips and zero failures. Later fixture changes are separate targeted
checks, not another full run. All 34 artifact identity, manifest input and
inventory tests passed. A second strict archive, APK and SBOM check passed
on `d29e41c696a45c4fb1daf154b7ffffd9d55a70a9`. On that same revision
all five debug UX matrix captures passed. Codex reviewed the 40 screens
and five layout criteria, with 45 checks verified. Some Discover and Sources
labels fall back to English in Hebrew mode. This was an AI visual review,
not physical device evidence. Any later release revision needs its own report.

The stable manifest URL returned HTTP 404. On Android 16 the public 12b
reported up to date after explicit beta opt-in and Check again. The local
13b reported inability to check. The signed beta metadata is older than the
local build and rejected by the manifest version policy. Do not downgrade or
silently switch users to a beta feed.

Local evidence is in ignored `app/build/reports/audit-2026-12-12/`, including
`public-12b/current-verification.md`, `verification.md`, the two ESET image
sets, DNS transcripts and signed-build screens. This is local evidence, not
a permanent public artifact store. Remaining release requirements include
the Galaxy warning disposition, physical signed APK smoke, revision-matched
UX sign-off and protected release provenance per [RELEASING.md](../../../RELEASING.md).

## Local 14b walkthrough

The **first local** signed 13.5.14b build (130514, 4,307,811 bytes,
SHA-256 `5856987bb5c087834efa5fbd842ef179fbc16683f17096707daa02d3ad0a24c0`)
used the same signer as 12b. This is **not** a public digest. ESET on Android
15 (module 34314, both optional application categories enabled) displayed
"No threats found" for the APK by name and again for the installed app.
The prior 581-file scan in the background was of 12b, not this candidate.
On macOS the separate ESET Cyber Security in-depth read-only scan of the
public 12b APK reported 880 scanned, 0 detections, 0 not scanned.

- Android 16: installed public 12b, added a personal test rule through the
  UI, upgraded in place and confirmed the same first-install timestamp,
  personal rule, local VPN choice and all three enabled sources. Home
  indicated protection had stopped on upgrade. One tap restored the VPN.
- Android 15: a fresh install handled refusal of VPN permission, retry and
  consent. Protection became active with about 87,700 blocked domains.
  The stale completion bar observed here is KT-HOME-001.
- Android 16: added a broken URL and saw HTTP 404 on the saved source.
  Corrected the URL to the StevenBlack `alternates/fakenews-only/hosts`
  list, used Apply, saw about 2,000 entries and no remaining Apply prompt.
  The checker identified the chosen source. Disabled the list, applied and
  enabled it again, leaving the three other sources enabled throughout.
- `100percentfedup.com`, `21stcenturywire.com` and `70news.wordpress.com`
  failed to resolve with the list enabled and all resolved after disabling
  it. Immediately after re-enabling, ordinary Android lookups still returned
  prior addresses. Direct fresh A queries to the VPN's configured DNS alias
  returned no answers for all three, while `example.org` returned two.
  After a VPN stop/start, ordinary lookups also reflected the new rules.
  An existing cached answer or connection is not evidence of a new DNS
  decision. The checker also showed "Blocked" while protection was off.
  KT-UI-005 removes the promise of immediate network changes.
- With protection on, Chrome displayed Ynet (including images and scroll),
  BBC and Wikipedia. KSP reached its privacy prompt. No consent was given.
  `doubleclick.net` resolved with protection off, not with it on. This is
  not proof that every ad on these sites disappeared.

## Revised signed 14b

Local 130514, 4,308,215 bytes, SHA-256
`80fb275091ed511abb6e8a5af6984312ef15af1b2c453e0164de4cc5d62fee55`.
One matching signer, v2 and v3 verified. Signed manifest, artifact identity,
checksums, SBOM and license boundary passed. Local builds have **no hosted
provenance**. Do not use a local hash to validate a future GitHub download.

- Android 15 verified the same SHA-256 in Downloads. ESET 12.1.4.0 displayed
  "No threats found" for the APK by name and then for the installed app.
  Evidence: `upgrade/m14-C-eset2.png`, `upgrade/m14-cFresh-install1.png`.
  The macOS ESET read-only in-depth pass reported 880 scanned, 0 detections
  and 0 not scanned. Neither finding determines what happened on the Galaxy.
- The Android 15 fresh install asked for VPN access on Start. Three sources
  became current, about 87,700 hosts were blocked and the prior stuck
  completion bar cleared. On Android 16, replacing the earlier local 14b kept
  the additional source, which appeared in the checker while the VPN was off.
  The result was labeled "Block rule" rather than a live connectivity verdict.
  After resume, all three custom test names and `doubleclick.net` failed to
  resolve; `example.org` resolved.
- Android 11 used a separate **direct public 12b to revised 14b upgrade**.
  Before upgrading, added a personal block for `example.net`, disabled Peter
  Lowe's list and applied. The UID (10170) and first-install time (16:30:01
  guest time) were identical across 130512 and 130514. The disabled list
  stayed off, the other two were current and the upgrade notice was visible.
  All three control names resolved with protection off. After one explicit
  resume, `example.net` and `doubleclick.net` failed to resolve while
  `example.org`, Ynet and KSP resolved.
- A pasted URL with a path matched the personal block. Adding an exception
  returned two A answers for `example.net`; removing it returned zero again,
  without deleting the original rule. Direct queries to the VPN DNS alias
  still returned two answers for `example.org` in both cases.

## Filter upgrade on signed candidates

Android 15, prior local build 130514, 4,308,432 bytes, SHA-256
`3765f3adaec26b42ab99b44a4948f22d90e051c6c22dc5a53fc015bfc138b0f7`.
An ESET file scan and installation notification both reported no threats.
The full workflow used ordinary on-screen controls and existing VPN consent:

- In Discover, selected MoaAB and Hosts Blocking, confirmed Subscribe selected
  and waited for both sources to load automatically. Home showed five enabled
  sources (about 367,300 hosts). Show subscribed found both. Cancelling removal
  preserved both. Confirming Unsubscribe selected returned Home to three current
  sources and about 87,700 blocked hosts. No stuck syncing message on recheck.
- Ten names were queried directly through the VPN before and after removal.
  `ads.microsoft.com`, `analytics.bigdata.samsung.com`,
  `metrics.media-amazon.com` and `telemetry.urs.microsoft.com` returned no
  addresses with the two lists and resolved without them. DoubleClick stayed
  blocked and example.org stayed reachable by DNS.
- For limited-support lists, checked the review path and added the
  [Japanese filter Plus source](https://raw.githubusercontent.com/Yuki2718/adblock2/main/japanese/jpf-plus.txt)
  by URL. With only that list added to the defaults, ten rules were imported
  and 646 lines skipped. Browser instructions became whole-domain blocks.
  The same URL also reproduced this on signed public 12b on Android 14.

Corrected local 130514, 4,310,098 bytes, SHA-256
`08cc0f169a1d3c398032985678e487fba57354d6c7e1f96dee3aa9d2981f791e`.
Verified one pinned v2/v3 signer, aligned APK, non-debuggable package, unchanged
permissions relative to 12b, signed metadata, checksums, SBOM and license report.
The file in Android 15 Downloads and installed base APK had the same hash.

- ESET 12.1.4.0, module 34314, reported "No threats found" for the file by
  name and on the subsequent in-depth device scan (583 files). Local evidence:
  `upgrade/m14-G-eset2.png`, `upgrade/r35-G-app-scan2.png`. ESET on macOS
  scanned 880 objects, none skipped, zero detections. The file scan runs after
  transfer. It does not test the Galaxy's browser, URL reputation or firmware.
- Android 15 in-place update: the four sources appeared due for refresh, the
  VPN required one explicit resume and the old YouTube rule initially remained
  active. After Update hosts, all four sources became current. The same list
  now had two rules and 660 skipped lines. No subscription had to be recreated.
  Two initial one-second probes timed out. In the complete repeat with a longer
  read window, all seven DNS responses arrived with response code zero.

| Direct A query | Before upgrade | After refresh |
| --- | ---: | ---: |
| www.youtube.com | 0 | 8 |
| kotobank.jp | 0 | 4 |
| digiday.jp | 0 | 4 |
| 54ads.com | 0 | 0 |
| ads.zippal.com | 0 | 0 |
| doubleclick.net | 0 | 0 |
| example.org | 2 | 2 |

Numbers are answers observed for that source revision, not universal DNS
counts or claims about cosmetic filtering. The stored syntax cannot be
reconstructed offline. Until a valid refresh, previous rules remain active.
If a source contains only unsupported rules, disable it and apply the change
to remove its old rules.

Android 11 retained UID 10170 and the same first-install time when upgrading
again from the earlier local build. Two sources refreshed and Peter Lowe
remained disabled. Direct queries found no addresses for the personal block
or DoubleClick, and returned A records for example.org, Ynet and KSP.

Android 16 on the same corrected local APK retained the custom StevenBlack
source and three defaults. After resume and refresh all four were current.
The three custom-list test names above and DoubleClick returned zero A
records; example.org returned two. The Home progress indicator cleared.

Additional checks on that corrected local APK:

- The Android 11 minified clean-start gate passed ten consecutive foreground
  checks with the same live process. Declining the system VPN request showed
  "Protection is off." Selecting Local VPN again, tapping Start protection
  and granting the request loaded the three defaults. Home displayed about
  87,700 blocked hosts. DoubleClick returned no A records, and example.org,
  Ynet, BBC, KSP and Wikipedia all returned at least one.
- Android 16 Chrome with the VPN and all four sources: Ynet loaded headlines,
  images and scrolled content. BBC and Wikipedia loaded. Walla presented a
  cookie banner, KSP its privacy prompt. Those are partial checks only;
  neither choice was accepted. On return Home showed protection active,
  four current sources and 217 blocked DNS requests for the *whole session*.
  The counter includes background traffic and is not a count of ads removed.
  Local evidence includes `upgrade/r36-G-ynet-scroll.png`,
  `upgrade/r36-G-ksp.png` and `upgrade/r36-G-post-browse.png`.
- Normal Android 16 reboot without opening AdAway: the guest logged user
  unlock at 17:53:09.189, the app process started for BootReceiver at
  17:53:32.919 and its VPN foreground service started at 17:53:33.724.
  The app did not crash. All three custom-list blocks and DoubleClick still
  returned no A records, while example.org returned two. This shows eventual
  restart with prior consent, not continuous filtering during boot.

## VPN Apply 13.5.16b

2026-12-13. Android 17, ARM64, 16 KiB pages, unrooted emulator. The
[15b release](https://github.com/stevesolun/AdAway/releases/tag/v13.5.15b)
was verified separately from local builds (APK SHA-256
`18bfc31cc33afcd0da930dfa062b6dd3c7c33ab6900eb862974d620e686ea836`).
Chrome showed a file warning on the earlier public download attempt. That
flow was cancelled. The separately verified APK was installed with ADB in
the disposable guest. No browser or antivirus exception was added.

### DNS timing

Start Local VPN with three current sources, add and apply a personal block
for example.org, search for it, toggle the switch, then tap Apply. Send 18
timed A queries to the tunnel DNS server over the next 3.07 s, alternating
example.org, example.net (allowed), and doubleclick.net (blocked). Match the
question, transaction ID, flags and presence or absence of answers. Repeat
with the rule enabled. In the initial 15b run, one direction exceeded the
6.1 s measurement window; this is not evidence that those packets were lost.
Repeat both directions with a 15 s deadline and no per-query retries:

| APK | Correct | Over 1 s | Max off | Max on |
| --- | ---: | ---: | ---: | ---: |
| Public 15b | 36/36 | 31 | 3273 ms | 2937 ms |
| Local 16b | 36/36 | 0 | 46 ms | 41 ms |
| Local 16b repeat under host test load | 36/36 | 0 | 171 ms | 114 ms |

The same guest upgraded in place to 130516 with verified signer, retained
the personal rule and showed that the VPN had stopped for the update.
Turning protection back on worked. The APK on the guest matched local
SHA-256 `249dbede6433aa549c66b7eb7db3bd346e29cb5f08f03632d0602d57567f1fba`.
These runs support [the index fix](https://github.com/stevesolun/AdAway/issues/37);
they are not worst-case guarantees or the result for the eventual public APK.
The separate Android 17 opt-in 5M VPN test measured 177996 ms to publish,
99 ms for 100 cold lookups, no root export, zero failures. Updater progress,
retry and layout: 24/24 instrumented checks passed.

### Security scope

ESET Mobile Security 12.1.4.0 from [ESET](https://support.eset.com/en/kb6563-install-eset-mobile-security-for-android-from-an-apk-file),
module 34316, reported no threats on the named local APK and the installed
application at 01:06:59. Potentially unwanted and potentially unsafe app
detection were both enabled for this pair; optional sample feedback was off.
The macOS in-depth read-only scan of the candidate reported 881 scanned,
zero skipped, zero detections. Evidence is local under
`app/build/reports/audit-2026-12-13/vpn-apply/`; use
`release-proof/candidate-eset-strict-{file,installed}.png` for the pair.
This does not test premium link protection, Samsung installation or the
original phone warning. S25-AV-001 remains open. Keep protections enabled
and do not override warnings.
