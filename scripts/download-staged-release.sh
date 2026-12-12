#!/usr/bin/env bash
# Only the signed-tag workflow may supply a prepublication bundle. The caller
# must still verify the six files, pinned signer and GitHub attestations.
set -euo pipefail
run_id="$1"
tag="$2"
out="$3"
if ! [[ "$run_id" =~ ^[1-9][0-9]*$ && "$tag" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]] ||
    [[ -n "${METADATA_SOURCE_COMMIT:-}${METADATA_SOURCE_REF:-}" ]]; then
  echo "Expected a stable tag, its release run ID and original metadata." >&2
  exit 1
fi

repo="${GITHUB_REPOSITORY:?}"
commit="$(gh api "repos/$repo/commits/$tag" --jq '.sha')"
origin="$(gh api "repos/$repo/actions/runs/$run_id" \
    --jq '[.event,.conclusion,.path,.head_branch,.head_sha] | join(" ")')"
if ! [[ "$commit" =~ ^[a-f0-9]{40}$ ]] ||
    [[ "$origin" != "push success .github/workflows/fork-release-apk.yml $tag $commit" ]]; then
  echo "Candidate is not from the successful release workflow for $tag." >&2
  exit 1
fi

gh run download "$run_id" --repo "$repo" --name stable-release-candidate --dir "$out"
for file in "AdAway_${tag#v}.apk" manifest.json adaway.cdx.json; do
  for path in "$out/$file" "$out/$file.sha256"; do
    if [[ ! -s "$path" || ! -f "$path" || -L "$path" ]]; then
      echo "Missing or invalid staged asset: $path" >&2
      exit 1
    fi
  done
done
