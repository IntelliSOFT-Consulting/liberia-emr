#!/usr/bin/env bash
# Which backend image a release must be upgraded from (release.yml, qa/upgrade/README.md).
#
#   scripts/release/upgrade-from.sh --version 1.1.0 --registry ghcr.io/intellisoft-consulting \
#       --site careysburg --first-release-from intellisoftdev/liberia-emr-backend-careysburg:1.0.1
#
# Prints one image reference. The previous release is the highest x.y.z git tag strictly lower
# than --version, so the tag being released is never its own "previous", and a patch to an older
# line upgrades from that line. Only exact x.y.z tags count: a prerelease (1.1.0-rc.1) and the
# module's liberiaemr-x.y.z tags are other things.
#
# With no lower tag this is the first release, and it upgrades from --first-release-from: the
# version published for facilities before release.yml published anything.
#
# Reads git only: no Docker, no network. UPGRADE_FROM_ROOT points it at another repository, for
# its tests (scripts/validate/tests/upgrade-from.test.sh).
set -euo pipefail

ROOT="${UPGRADE_FROM_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
VERSION=""
REGISTRY=""
SITE=""
FIRST_FROM=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --version)            VERSION="$2";    shift 2 ;;
    --registry)           REGISTRY="$2";   shift 2 ;;
    --site)               SITE="$2";       shift 2 ;;
    --first-release-from) FIRST_FROM="$2"; shift 2 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done

XYZ='(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)'
[[ "$VERSION" =~ ^$XYZ$ ]] || { echo "refusing: --version must be x.y.z (got '$VERSION')" >&2; exit 2; }
[[ -n "$REGISTRY" && -n "$SITE" && -n "$FIRST_FROM" ]] \
  || { echo "--registry, --site and --first-release-from are required" >&2; exit 2; }

# A shallow checkout has no other tags, so every release would look like the first.
[[ "$(git -C "$ROOT" rev-parse --is-shallow-repository)" == false ]] \
  || { echo "refusing: shallow checkout, so earlier release tags are missing (use fetch-depth: 0)" >&2; exit 1; }

# Prints the highest of the versions on stdin that is strictly lower than $1, or nothing.
highest_below() {
  { cat; echo "$1"; } | sort -t. -k1,1n -k2,2n -k3,3n -u | awk -v v="$1" '$0 == v { below = prev } { prev = $0 } END { print below }'
}

tags="$(git -C "$ROOT" tag --list | grep -xE "$XYZ" || true)"
previous="$(printf '%s\n' "$tags" | sed '/^$/d' | highest_below "$VERSION")"

if [[ -n "$previous" ]]; then
  echo "previous release of $VERSION: $previous" >&2
  echo "$REGISTRY/liberia-emr-backend-$SITE:$previous"
  exit 0
fi

first_version="${FIRST_FROM##*:}"
[[ "$first_version" =~ ^$XYZ$ ]] \
  || { echo "refusing: --first-release-from must end in :x.y.z (got '$FIRST_FROM')" >&2; exit 2; }
[[ "$(echo "$first_version" | highest_below "$VERSION")" == "$first_version" ]] \
  || { echo "refusing: $VERSION is not higher than $first_version, which is already published ($FIRST_FROM)" >&2; exit 1; }
echo "no release tag lower than $VERSION: this is the first release, so it upgrades from $FIRST_FROM" >&2
echo "$FIRST_FROM"
