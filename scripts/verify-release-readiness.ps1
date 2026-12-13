param(
    [string] $ReleaseArtifactReport = "release-artifacts/verification-report.md",
    [string] $PhysicalSmokeReport = "release-smoke/release-smoke-report.md",
    [string] $UxSignOffReport = "app/build/reports/ux-matrix/ux-signoff-report.md",
    [string] $UxReviewPacket = "",
    [string] $LicenseBoundaryReport = `
            "app/build/reports/license-boundary/license-boundary-report.md",
    [string] $ReportPath = "release-readiness-report.md"
)

$ErrorActionPreference = "Stop"

function Resolve-RepoPath([string] $path) {
    if ([System.IO.Path]::IsPathRooted($path)) {
        return $path
    }
    return (Join-Path (Get-Location) $path)
}

function Read-RequiredReport(
    [System.Collections.Generic.List[string]] $issues,
    [string] $label,
    [string] $path
) {
    $resolved = Resolve-RepoPath $path
    if (-not (Test-Path -LiteralPath $resolved -PathType Leaf)) {
        $issues.Add("$label report is missing: $path")
        return ""
    }
    $content = Get-Content -Raw -LiteralPath $resolved
    if ([string]::IsNullOrWhiteSpace($content)) {
        $issues.Add("$label report is empty: $path")
    }
    return $content
}

function Test-ReportMarkers(
    [System.Collections.Generic.List[string]] $issues,
    [string] $label,
    [string] $content,
    [string[]] $requiredMarkers
) {
    if ([string]::IsNullOrWhiteSpace($content)) {
        return $false
    }

    $passed = $true
    foreach ($marker in $requiredMarkers) {
        $pattern = '(?m)^' + [Regex]::Escape($marker) + '[ \t]*\r?$'
        if ($marker.EndsWith(':')) {
            $pattern = '(?m)^' + [Regex]::Escape($marker) + '[ \t]*[^\r\n]+\r?$'
        }
        if ([Regex]::Matches($content, $pattern).Count -ne 1) {
            $issues.Add("$label report must contain '$marker'.")
            $passed = $false
        }
    }
    return $passed
}

function Format-Status([bool] $passed) {
    if ($passed) {
        return "passed"
    }
    return "failed"
}

function Normalize-Sha256([string] $value) {
    return ($value -replace "[:\s]", "").ToLowerInvariant()
}

function Get-ReportSha256([string] $path) {
    if ([string]::IsNullOrWhiteSpace($path)) {
        return "not-provided"
    }
    $resolved = Resolve-RepoPath $path
    if (-not (Test-Path -LiteralPath $resolved -PathType Leaf)) {
        return "not-provided"
    }
    return (Get-FileHash -Algorithm SHA256 -LiteralPath $resolved).Hash.ToLowerInvariant()
}

function Get-ReportField(
    [System.Collections.Generic.List[string]] $issues,
    [string] $label,
    [string] $content,
    [string] $fieldName
) {
    if ([string]::IsNullOrWhiteSpace($content)) {
        return ""
    }

    $pattern = "(?m)^-[ \t]*" + [Regex]::Escape($fieldName) + ":[ \t]*(.+?)[ \t]*\r?$"
    $matches = [Regex]::Matches($content, $pattern)
    if ($matches.Count -ne 1) {
        $issues.Add("$label report must contain exactly one '$fieldName'.")
        return ""
    }
    return $matches[0].Groups[1].Value.Trim()
}

function Get-OptionalReportField(
    [string] $content,
    [string] $fieldName
) {
    if ([string]::IsNullOrWhiteSpace($content)) {
        return "not-provided"
    }

    $pattern = "(?m)^-\s*" + [Regex]::Escape($fieldName) + ":\s*(.+?)\s*$"
    $match = [Regex]::Match($content, $pattern)
    if (-not $match.Success) {
        return "not-provided"
    }
    return $match.Groups[1].Value.Trim()
}

function Get-NormalizedOptionalReportSha256(
    [string] $content,
    [string] $fieldName
) {
    return Normalize-Sha256 (Get-OptionalReportField $content $fieldName)
}

function Normalize-SourceCommit([string] $value) {
    return $value.Trim().ToLowerInvariant()
}

function Test-SourceCommitValue(
    [System.Collections.Generic.List[string]] $issues,
    [string] $label,
    [string] $value
) {
    if ($value -notmatch "^[0-9a-fA-F]{40}$") {
        $issues.Add("$label report must include a 40-hex Source commit.")
        return $false
    }
    return $true
}

function Test-SourceCommitIdentity(
    [System.Collections.Generic.List[string]] $issues,
    [string] $releaseArtifactText,
    [string] $physicalSmokeText,
    [string] $uxSignOffText,
    [string] $licenseBoundaryText
) {
    if ([string]::IsNullOrWhiteSpace($releaseArtifactText) -or
            [string]::IsNullOrWhiteSpace($physicalSmokeText) -or
            [string]::IsNullOrWhiteSpace($uxSignOffText) -or
            [string]::IsNullOrWhiteSpace($licenseBoundaryText)) {
        return $false
    }

    $passed = $true
    $releaseCommit = Get-ReportField $issues "Release artifact verification" `
        $releaseArtifactText "Artifact source commit"
    $smokeCommit = Get-ReportField $issues "Physical release smoke" `
        $physicalSmokeText "Artifact source commit"
    $uxCommit = Get-ReportField $issues "UX sign-off" $uxSignOffText "Source commit"
    $licenseCommit = Get-ReportField $issues "License boundary" `
        $licenseBoundaryText "Source commit"

    $passed = (Test-SourceCommitValue $issues "release artifact" $releaseCommit) -and $passed
    $passed = (Test-SourceCommitValue $issues "physical smoke" $smokeCommit) -and $passed
    $passed = (Test-SourceCommitValue $issues "UX sign-off" $uxCommit) -and $passed
    $passed = (Test-SourceCommitValue $issues "license boundary" $licenseCommit) -and $passed
    if (-not $passed) {
        return $false
    }

    $normalizedReleaseCommit = Normalize-SourceCommit $releaseCommit
    foreach ($entry in @(
            @{ Label = "physical smoke"; Value = $smokeCommit },
            @{ Label = "UX sign-off"; Value = $uxCommit },
            @{ Label = "license boundary"; Value = $licenseCommit })) {
        $normalizedCommit = Normalize-SourceCommit $entry["Value"]
        if ($normalizedCommit -ne $normalizedReleaseCommit) {
            $issues.Add("release artifact Source commit '$normalizedReleaseCommit' does " +
                    "not match $($entry["Label"]) Source commit '$normalizedCommit'.")
            $passed = $false
        }
    }

    return $passed
}

function Test-ArtifactProvenance(
    [System.Collections.Generic.List[string]] $issues,
    [string] $label,
    [string] $content
) {
    $before = $issues.Count
    $commit = Get-ReportField $issues $label $content 'Artifact source commit'
    $tag = Get-ReportField $issues $label $content 'Release tag'
    $ref = Get-ReportField $issues $label $content 'Artifact source ref'
    $workflow = Get-ReportField $issues $label $content 'Artifact source workflow'
    $tooling = Get-ReportField $issues $label $content 'Tooling source commit'
    $provenance = Get-ReportField $issues $label $content 'Artifact provenance'
    if ($tag -cnotmatch '^v[0-9][0-9A-Za-z._-]*$' -or $ref -cne "refs/tags/$tag" -or
            $workflow -cne 'stevesolun/AdAway/.github/workflows/fork-release-apk.yml' -or
            $tooling -notmatch '^[0-9a-fA-F]{40}$' -or $commit -notmatch '^[0-9a-fA-F]{40}$' -or
            $provenance -cne 'verified') {
        $issues.Add("$label must bind verified artifact tag/ref/workflow and identify tooling separately.")
    }
    if ($label -eq 'Release artifact verification') {
        $metadataCommit = Get-ReportField $issues $label $content 'Metadata source commit'
        $metadataRef = Get-ReportField $issues $label $content 'Metadata source ref'
        $metadataWorkflow = Get-ReportField $issues $label $content 'Metadata source workflow'
        $originalMetadata = $metadataWorkflow -ceq $workflow -and
            $metadataCommit -ceq $commit -and $metadataRef -ceq $ref
        $refreshedMetadata = $metadataWorkflow -ceq `
            'stevesolun/AdAway/.github/workflows/refresh-update-manifest.yml' -and
            $metadataCommit -cmatch '^[0-9a-f]{40}$' -and
            $metadataRef -cmatch '^refs/heads/[A-Za-z0-9_./-]+$'
        if (-not ($originalMetadata -or $refreshedMetadata)) {
            $issues.Add('Release metadata must have explicit original or refreshed provenance.')
        }
    }
    return $issues.Count -eq $before
}

function Test-ReleaseIdentity(
    [System.Collections.Generic.List[string]] $issues,
    [string] $releaseArtifactText,
    [string] $physicalSmokeText
) {
    if ([string]::IsNullOrWhiteSpace($releaseArtifactText) -or
            [string]::IsNullOrWhiteSpace($physicalSmokeText)) {
        return $false
    }

    $passed = $true
    foreach ($field in @('Package', 'APK version', 'APK versionCode')) {
        $artifactValue = Get-ReportField $issues 'Release artifact verification' $releaseArtifactText $field
        $smokeValue = Get-ReportField $issues 'Physical release smoke' $physicalSmokeText $field
        if ($artifactValue -cne $smokeValue -or [string]::IsNullOrWhiteSpace($artifactValue)) {
            $issues.Add("Release artifact and physical smoke $field must match.")
            $passed = $false
        }
    }
    $artifactReleaseTag = Get-ReportField $issues "Release artifact verification" `
        $releaseArtifactText "Release tag"
    $smokeReleaseTag = Get-ReportField $issues "Physical release smoke" `
        $physicalSmokeText "Release tag"
    if ($artifactReleaseTag -notmatch "^v[^/\s]+$") {
        $issues.Add("release artifact report must include a release tag such as v13.5.0.")
        $passed = $false
    }
    if ($smokeReleaseTag -notmatch "^v[^/\s]+$") {
        $issues.Add("physical smoke report must include a release tag such as v13.5.0.")
        $passed = $false
    }
    if ($artifactReleaseTag -match "^v[^/\s]+$" -and
            $smokeReleaseTag -match "^v[^/\s]+$" -and
            $artifactReleaseTag -ne $smokeReleaseTag) {
        $issues.Add("release artifact Release tag '$artifactReleaseTag' does not match " +
                "physical smoke Release tag '$smokeReleaseTag'.")
        $passed = $false
    }

    $artifactApk = Get-ReportField $issues "Release artifact verification" `
        $releaseArtifactText "APK"
    $smokeApk = Get-ReportField $issues "Physical release smoke" $physicalSmokeText "APK"
    if (-not [string]::IsNullOrWhiteSpace($artifactApk) -and
            -not [string]::IsNullOrWhiteSpace($smokeApk) -and
            $artifactApk -ne $smokeApk) {
        $issues.Add("release artifact APK '$artifactApk' does not match physical smoke APK " +
                "'$smokeApk'.")
        $passed = $false
    }

    $artifactApkSha256 = Normalize-Sha256 (Get-ReportField $issues `
        "Release artifact verification" $releaseArtifactText "APK SHA-256")
    $smokeApkSha256 = Normalize-Sha256 (Get-ReportField $issues `
        "Physical release smoke" $physicalSmokeText "APK SHA-256")
    if (-not [string]::IsNullOrWhiteSpace($artifactApkSha256) -and
            -not [string]::IsNullOrWhiteSpace($smokeApkSha256) -and
            $artifactApkSha256 -ne $smokeApkSha256) {
        $issues.Add("release artifact APK SHA-256 '$artifactApkSha256' does not match " +
                "physical smoke APK SHA-256 '$smokeApkSha256'.")
        $passed = $false
    }

    $artifactCertSha256 = Normalize-Sha256 (Get-ReportField $issues `
        "Release artifact verification" $releaseArtifactText "APK certificate SHA-256")
    $smokeCertSha256 = Get-ReportField $issues "Physical release smoke" `
        $physicalSmokeText "Signer certificate SHA-256"
    if ($smokeCertSha256 -eq "not-checked") {
        $issues.Add("physical smoke report must include a checked signer certificate SHA-256.")
        $passed = $false
    } else {
        $normalizedSmokeCert = Normalize-Sha256 $smokeCertSha256
        if (-not [string]::IsNullOrWhiteSpace($artifactCertSha256) -and
                -not [string]::IsNullOrWhiteSpace($normalizedSmokeCert) -and
                $artifactCertSha256 -ne $normalizedSmokeCert) {
            $issues.Add("release artifact signer certificate '$artifactCertSha256' does not " +
                    "match physical smoke signer certificate '$normalizedSmokeCert'.")
            $passed = $false
        }
    }

    return $passed
}

function Test-PhysicalSmokeEvidence(
    [System.Collections.Generic.List[string]] $issues,
    [string] $physicalSmokeText
) {
    if ([string]::IsNullOrWhiteSpace($physicalSmokeText)) {
        return $false
    }

    $passed = $true
    $packageName = Get-ReportField $issues "Physical release smoke" $physicalSmokeText "Package"
    if ([string]::IsNullOrWhiteSpace($packageName) -or $packageName -eq "not-provided") {
        $issues.Add("physical smoke report must include the checked package name.")
        $passed = $false
    }

    $signerCheck = Get-ReportField $issues "Physical release smoke" `
        $physicalSmokeText "Signer certificate check"
    if (-not $signerCheck.Equals("true", [System.StringComparison]::OrdinalIgnoreCase)) {
        $issues.Add("physical smoke report must have Signer certificate check: True.")
        $passed = $false
    }

    $deviceSerialHash = Normalize-Sha256 (Get-ReportField $issues "Physical release smoke" `
            $physicalSmokeText "Device serial SHA-256")
    if ($deviceSerialHash -notmatch "^[0-9a-f]{64}$") {
        $issues.Add("physical smoke report must include a SHA-256-shaped device serial hash.")
        $passed = $false
    }

    $launchPid = Get-ReportField $issues "Physical release smoke" `
        $physicalSmokeText "Launch pid observed"
    $parsedPid = 0
    if (-not [int]::TryParse($launchPid, [ref] $parsedPid) -or $parsedPid -le 0) {
        $issues.Add("physical smoke report must include a positive launch pid.")
        $passed = $false
    }

    return $passed
}

function Test-ReleaseArtifactEvidence(
    [System.Collections.Generic.List[string]] $issues,
    [string] $releaseArtifactText
) {
    if ([string]::IsNullOrWhiteSpace($releaseArtifactText)) {
        return $false
    }

    $passed = $true
    $expectedCertSha256 = Get-ReportField $issues "Release artifact verification" `
        $releaseArtifactText "Expected certificate SHA-256"
    if ([string]::IsNullOrWhiteSpace($expectedCertSha256) -or
            $expectedCertSha256 -eq "not-provided") {
        $issues.Add("release artifact report must include a checked expected certificate " +
                "SHA-256.")
        $passed = $false
    }

    $manifestCertSha256 = Get-ReportField $issues "Release artifact verification" `
        $releaseArtifactText "Manifest certificate SHA-256"
    $normalizedExpectedCert = Normalize-Sha256 $expectedCertSha256
    $normalizedManifestCert = Normalize-Sha256 $manifestCertSha256
    $actualCert = Normalize-Sha256 (Get-ReportField $issues 'Release artifact verification' `
            $releaseArtifactText 'APK certificate SHA-256')
    $apkHash = Get-ReportField $issues 'Release artifact verification' $releaseArtifactText 'APK SHA-256'
    $package = Get-ReportField $issues 'Release artifact verification' $releaseArtifactText 'Package'
    $version = Get-ReportField $issues 'Release artifact verification' $releaseArtifactText 'APK version'
    $tag = Get-ReportField $issues 'Release artifact verification' $releaseArtifactText 'Release tag'
    $code = Get-ReportField $issues 'Release artifact verification' $releaseArtifactText 'APK versionCode'
    if ($actualCert -notmatch '^[0-9a-f]{64}$' -or $actualCert -cne $normalizedManifestCert -or
            $actualCert -cne $normalizedExpectedCert -or $apkHash -cnotmatch '^[0-9a-f]{64}$' -or
            $package -cne 'org.adaway' -or "v$version" -cne $tag -or
            $code -cnotmatch '^[1-9][0-9]*$') {
        $issues.Add('Release artifact report must contain consistent verified APK identity and hashes.')
        $passed = $false
    }
    if (-not [string]::IsNullOrWhiteSpace($normalizedExpectedCert) -and
            -not [string]::IsNullOrWhiteSpace($normalizedManifestCert) -and
            $expectedCertSha256 -ne "not-provided" -and
            $normalizedExpectedCert -ne $normalizedManifestCert) {
        $issues.Add("release artifact expected certificate '$normalizedExpectedCert' does " +
                "not match manifest certificate '$normalizedManifestCert'.")
        $passed = $false
    }

    return $passed
}

function Test-LicenseBoundaryReleaseArtifact(
    [System.Collections.Generic.List[string]] $issues,
    [string] $licenseBoundaryText,
    [string] $releaseArtifactText
) {
    if ([string]::IsNullOrWhiteSpace($licenseBoundaryText)) {
        return $false
    }

    $passed = $true
    $sourceMode = Get-ReportField $issues "License boundary" `
        $licenseBoundaryText "Source mode"
    if ($sourceMode -ne "GitTracked") {
        $issues.Add("license boundary report must use Source mode: GitTracked for release " +
                "readiness.")
        $passed = $false
    }

    $strictSourceArchive = Get-ReportField $issues "License boundary" `
        $licenseBoundaryText "Strict source archive"
    if ($strictSourceArchive -ne "true") {
        $issues.Add("license boundary report must use Strict source archive: true.")
        $passed = $false
    }

    $strictArtifacts = Get-ReportField $issues "License boundary" `
        $licenseBoundaryText "Strict artifacts"
    if ($strictArtifacts -ne "true") {
        $issues.Add("license boundary report must use Strict artifacts: true.")
        $passed = $false
    }

    $licenseApk = Get-ReportField $issues "License boundary" $licenseBoundaryText "APK"
    if ([string]::IsNullOrWhiteSpace($licenseApk) -or $licenseApk -eq "not-provided") {
        $issues.Add("license boundary report must include the release APK artifact name.")
        $passed = $false
    }

    $licenseSbom = Get-ReportField $issues "License boundary" $licenseBoundaryText "SBOM"
    if ([string]::IsNullOrWhiteSpace($licenseSbom) -or $licenseSbom -eq "not-provided") {
        $issues.Add("license boundary report must include the release SBOM artifact name.")
        $passed = $false
    }

    if (-not [string]::IsNullOrWhiteSpace($releaseArtifactText)) {
        $artifactApk = Get-ReportField $issues "Release artifact verification" `
            $releaseArtifactText "APK"
        if (-not [string]::IsNullOrWhiteSpace($artifactApk) -and
                -not [string]::IsNullOrWhiteSpace($licenseApk) -and
                $artifactApk -ne $licenseApk) {
            $issues.Add("license boundary APK '$licenseApk' does not match release " +
                    "artifact APK '$artifactApk'.")
            $passed = $false
        }

        $artifactSbom = Get-ReportField $issues "Release artifact verification" `
            $releaseArtifactText "SBOM"
        if (-not [string]::IsNullOrWhiteSpace($artifactSbom) -and
                -not [string]::IsNullOrWhiteSpace($licenseSbom) -and
                $artifactSbom -ne $licenseSbom) {
            $issues.Add("license boundary SBOM '$licenseSbom' does not match release " +
                    "artifact SBOM '$artifactSbom'.")
            $passed = $false
        }
    }

    return $passed
}

function Test-UxSignOffEvidence(
    [System.Collections.Generic.List[string]] $issues,
    [string] $uxSignOffText,
    [string] $releaseArtifactText
) {
    if ([string]::IsNullOrWhiteSpace($UxReviewPacket)) {
        $issues.Add("UX review packet is required for final readiness (-UxReviewPacket).")
        return $false
    }
    $resolvedPacket = Resolve-RepoPath $UxReviewPacket
    if (-not (Test-Path -LiteralPath $resolvedPacket -PathType Leaf)) {
        $issues.Add("UX review packet is missing: $UxReviewPacket")
        return $false
    }

    $before = $issues.Count
    $reviewer = Get-ReportField $issues "UX sign-off" $uxSignOffText "Reviewer"
    if ([string]::IsNullOrWhiteSpace($reviewer) -or $reviewer -eq "not-provided") {
        $issues.Add("UX sign-off report must include a reviewer identity.")
    }

    $artifactCommit = Get-ReportField $issues "Release artifact verification" `
            $releaseArtifactText "Artifact source commit"
    $signOffCommit = Get-ReportField $issues "UX sign-off" $uxSignOffText "Source commit"
    $packetCommit = Get-ReportField $issues "UX sign-off" $uxSignOffText "Review packet source commit"
    if ($artifactCommit -notmatch '^[0-9a-fA-F]{40}$' -or
            $packetCommit -ne $artifactCommit -or $packetCommit -ne $signOffCommit) {
        $issues.Add("Review packet source commit must match the UX sign-off and artifact source commits.")
    }

    $artifactApkSha256 = Get-ReportField $issues "Release artifact verification" `
            $releaseArtifactText "APK SHA-256"
    # Count malformed headers too; Get-ReportField trims values and skips empty fields.
    $apkHeaders = @($uxSignOffText -split '\r?\n' -match '^\s*-\s*APK\s+SHA-256\b')
    if ($apkHeaders.Count -ne 1 -or $apkHeaders[0] -cnotmatch '^- APK SHA-256: [0-9a-f]{64}$') {
        $issues.Add("UX sign-off APK SHA-256 must appear exactly once as 64 lowercase hex characters.")
    } elseif ($apkHeaders[0] -cne "- APK SHA-256: $artifactApkSha256") {
        $issues.Add("UX sign-off APK SHA-256 does not match the release artifact APK SHA-256.")
    }

    $reviewPacket = Get-ReportField $issues "UX sign-off" $uxSignOffText "Review packet"
    if ($reviewPacket -eq "not-provided" -or
            $reviewPacket -cne [System.IO.Path]::GetFileName($resolvedPacket)) {
        $issues.Add("UX sign-off Review packet does not match the supplied packet filename.")
    }

    $reportedPacketSha256 = Normalize-Sha256 (Get-ReportField $issues "UX sign-off" `
            $uxSignOffText "Review packet SHA-256")
    $actualPacketSha256 = Get-ReportSha256 $resolvedPacket
    if ($actualPacketSha256 -notmatch '^[0-9a-f]{64}$' -or
            $reportedPacketSha256 -ne $actualPacketSha256) {
        $issues.Add("UX review packet SHA-256 '$actualPacketSha256' does not match " +
                "UX sign-off Review packet SHA-256 '$reportedPacketSha256'.")
    }
    if ($issues.Count -ne $before) {
        return $false
    }

    # Recheck against the artifact revision, not the checkout running readiness.
    $savedSha = $env:GITHUB_SHA
    $verificationReport = [System.IO.Path]::GetTempFileName()
    try {
        $env:GITHUB_SHA = $artifactCommit
        & (Join-Path $PSScriptRoot "verify-ux-signoff.ps1") -ReviewPacket $resolvedPacket `
                -Reviewer $reviewer -ReportPath $verificationReport 6>$null
        if (-not $?) {
            $issues.Add("UX review packet failed verify-ux-signoff.ps1 validation.")
            return $false
        }
        $verified = Read-RequiredReport $issues "Rechecked UX sign-off" $verificationReport
        $verifiedHash = Get-ReportField $issues "Rechecked UX sign-off" $verified "Review packet SHA-256"
        if ($verifiedHash -cne $actualPacketSha256) {
            $issues.Add("UX review packet SHA-256 changed during verification.")
        }
        foreach ($field in @("APK SHA-256", "Status", "Checked items", "Unchecked items", "Issues")) {
            $reported = Get-ReportField $issues "UX sign-off" $uxSignOffText $field
            $actual = Get-ReportField $issues "Rechecked UX sign-off" $verified $field
            if ($reported -cne $actual) {
                $issues.Add("UX sign-off $field does not match the result from verify-ux-signoff.ps1.")
            }
        }
    } catch {
        $issues.Add("UX review packet verification failed: $($_.Exception.Message)")
    } finally {
        $env:GITHUB_SHA = $savedSha
        Remove-Item -LiteralPath $verificationReport -Force
    }

    return $issues.Count -eq $before
}

function Write-ReadinessReport(
    [string] $status,
    [bool] $releaseArtifactPassed,
    [bool] $physicalSmokePassed,
    [bool] $releaseIdentityPassed,
    [bool] $sourceCommitPassed,
    [bool] $uxSignOffPassed,
    [bool] $licenseBoundaryPassed,
    [System.Collections.Generic.List[string]] $issues
) {
    $resolvedReport = [System.IO.Path]::GetFullPath((Resolve-RepoPath $ReportPath))
    $reportDirectory = Split-Path -Parent $resolvedReport
    if (-not [string]::IsNullOrWhiteSpace($reportDirectory)) {
        New-Item -ItemType Directory -Force $reportDirectory | Out-Null
    }

    $releaseTag = Get-OptionalReportField $releaseArtifactText "Release tag"
    $releaseApk = Get-OptionalReportField $releaseArtifactText "APK"
    $releaseApkSha256 = Get-NormalizedOptionalReportSha256 $releaseArtifactText "APK SHA-256"
    $releaseSbom = Get-OptionalReportField $releaseArtifactText "SBOM"
    $sourceCommit = Get-OptionalReportField $releaseArtifactText "Artifact source commit"
    $uxPacketSha256 = Get-NormalizedOptionalReportSha256 `
        $uxSignOffText "Review packet SHA-256"

    $lines = New-Object System.Collections.Generic.List[string]
    $lines.Add("# Release Readiness Report")
    $lines.Add("")
    $lines.Add("- Status: $status")
    $lines.Add("- Release tag: $releaseTag")
    $lines.Add("- APK: $releaseApk")
    $lines.Add("- APK SHA-256: $releaseApkSha256")
    $lines.Add("- SBOM: $releaseSbom")
    $lines.Add("- Artifact source commit: $sourceCommit")
    $lines.Add("- UX review packet SHA-256: $uxPacketSha256")
    $lines.Add("- UX review packet file SHA-256: $(Get-ReportSha256 $UxReviewPacket)")
    $lines.Add("- Release artifact verification: $(Format-Status $releaseArtifactPassed)")
    $lines.Add("- Physical release smoke: $(Format-Status $physicalSmokePassed)")
    $lines.Add("- Release identity consistency: $(Format-Status $releaseIdentityPassed)")
    $lines.Add("- Source commit consistency: $(Format-Status $sourceCommitPassed)")
    $lines.Add("- UX sign-off: $(Format-Status $uxSignOffPassed)")
    $lines.Add("- License boundary: $(Format-Status $licenseBoundaryPassed)")
    $lines.Add("- Release artifact report SHA-256: $(Get-ReportSha256 $ReleaseArtifactReport)")
    $lines.Add("- Physical smoke report SHA-256: $(Get-ReportSha256 $PhysicalSmokeReport)")
    $lines.Add("- UX sign-off report SHA-256: $(Get-ReportSha256 $UxSignOffReport)")
    $lines.Add("- License boundary report SHA-256: $(Get-ReportSha256 $LicenseBoundaryReport)")
    $lines.Add("- Issues: $($issues.Count)")
    if ($issues.Count -gt 0) {
        $lines.Add("")
        $lines.Add("## Issues")
        foreach ($issue in $issues | Select-Object -First 200) {
            $lines.Add("- $issue")
        }
    }

    Set-Content -LiteralPath $resolvedReport -Value $lines -Encoding UTF8
    Write-Host "Release readiness report=$resolvedReport"
}

$issues = New-Object System.Collections.Generic.List[string]

$releaseArtifactText = Read-RequiredReport $issues "Release artifact verification" `
    $ReleaseArtifactReport
$physicalSmokeText = Read-RequiredReport $issues "Physical release smoke" $PhysicalSmokeReport
$uxSignOffText = Read-RequiredReport $issues "UX sign-off" $UxSignOffReport
$licenseBoundaryText = Read-RequiredReport $issues "License boundary" $LicenseBoundaryReport

$releaseArtifactPassed = Test-ReportMarkers $issues "Release artifact verification" `
    $releaseArtifactText @(
        "# Release Artifact Verification Report",
        "- Status: passed",
        "- Artifact source commit:",
        "- APK identity: verified",
        "- APK debuggable: false",
        "- Release tag:",
        "- APK:",
        "- SBOM:",
        "- APK SHA-256:",
        "- Expected certificate SHA-256:",
        "- Manifest certificate SHA-256:",
        "- Checksum verification: passed",
        "- Manifest signature: passed",
        "- Manifest payload: passed",
        "- Attestations: verified",
        "- Attested artifacts: 6"
    )
$releaseArtifactPassed = $releaseArtifactPassed -and
        (Test-ReleaseArtifactEvidence $issues $releaseArtifactText)
$releaseArtifactPassed = (Test-ArtifactProvenance $issues 'Release artifact verification' `
        $releaseArtifactText) -and $releaseArtifactPassed
$physicalSmokePassed = Test-ReportMarkers $issues "Physical release smoke" $physicalSmokeText @(
        "# Release Smoke Report",
        "- Status: passed",
        "- Artifact source commit:",
        "- APK identity: verified",
        "- APK debuggable: false",
        "- Mode: physical-device",
        "- Release tag:",
        "- APK:",
        "- APK SHA-256:",
        "- Package:",
        "- Signer certificate check:",
        "- Signer certificate SHA-256:",
        "- Physical device: verified-real-device",
        "- Device serial SHA-256:",
        "- Launch pid observed:"
    )
$physicalSmokePassed = $physicalSmokePassed -and
        (Test-PhysicalSmokeEvidence $issues $physicalSmokeText)
$physicalSmokePassed = (Test-ArtifactProvenance $issues 'Physical release smoke' `
        $physicalSmokeText) -and $physicalSmokePassed
$uxSignOffPassed = Test-ReportMarkers $issues "UX sign-off" $uxSignOffText @(
        "# UX Sign-Off Report",
        "- Status: passed",
        "- Source commit:",
        "- Review packet source commit:",
        "- Reviewer:",
        "- Review packet:",
        "- Review packet SHA-256:",
        "- Checked items: 45",
        "- Unchecked items: 0",
        "- Issues: 0"
    )
$uxSignOffPassed = $uxSignOffPassed -and `
        (Test-UxSignOffEvidence $issues $uxSignOffText $releaseArtifactText)
$licenseBoundaryPassed = Test-ReportMarkers $issues "License boundary" $licenseBoundaryText @(
        "# License Boundary Report",
        "- Status: passed",
        "- Source commit:",
        "- Source mode:",
        "- Strict source archive:",
        "- Strict artifacts:",
        "- APK:",
        "- SBOM:",
        "- MIT release status: blocked until GPL-derived material is cleared",
        "- Issues: 0"
    )
$licenseBoundaryPassed = $licenseBoundaryPassed -and
        (Test-LicenseBoundaryReleaseArtifact $issues $licenseBoundaryText $releaseArtifactText)
$releaseIdentityPassed = Test-ReleaseIdentity $issues $releaseArtifactText $physicalSmokeText
$sourceCommitPassed = Test-SourceCommitIdentity $issues $releaseArtifactText $physicalSmokeText `
        $uxSignOffText $licenseBoundaryText

if ($issues.Count -gt 0) {
    Write-ReadinessReport "failed" $releaseArtifactPassed $physicalSmokePassed `
        $releaseIdentityPassed $sourceCommitPassed $uxSignOffPassed `
        $licenseBoundaryPassed $issues
    foreach ($issue in $issues) {
        [Console]::Error.WriteLine($issue)
    }
    exit 1
}

Write-ReadinessReport "passed" $releaseArtifactPassed $physicalSmokePassed `
    $releaseIdentityPassed $sourceCommitPassed $uxSignOffPassed $licenseBoundaryPassed $issues
Write-Host "Release readiness verification passed."
