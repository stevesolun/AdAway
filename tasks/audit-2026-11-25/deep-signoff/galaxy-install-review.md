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
