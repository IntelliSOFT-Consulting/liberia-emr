#!/usr/bin/env bash
# Gives a build that main already published a version number facilities can pin.
#
#   scripts/release/publish-version.sh --version 1.0.1 --build <full commit> --site careysburg [--dry-run]
#
# Every merge to main pushes its images under the commit, after CI's gate passed. This copies
# those images to <version> inside the registry: nothing is rebuilt, so the version is byte for
# byte the build that was tested. The backend and frontend get the per-site names a facility
# deploys (image-refs.sh, LE-360).
#
# A published version never changes: a tag that already holds another build stops the run
# before anything is pushed. Running again with the same build is safe, and finishes a run that
# stopped part way. Used by .github/workflows/publish-version.yml.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
REGISTRY="${REGISTRY:-intellisoftdev}"
VERSION=""
BUILD=""
SITE=""
DRY_RUN=false

while [[ $# -gt 0 ]]; do
  case "$1" in
    --version) VERSION="$2"; shift 2 ;;
    --build)   BUILD="$2";   shift 2 ;;
    --site)    SITE="$2";    shift 2 ;;
    --dry-run) DRY_RUN=true; shift ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done

[[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "refusing: version must be x.y.z (got '$VERSION')" >&2; exit 2; }
[[ "$BUILD" =~ ^[0-9a-f]{40}$ ]] || { echo "refusing: build must be the full 40-character commit (got '$BUILD')" >&2; exit 2; }
# main builds the unsuffixed backend and frontend with the Careysburg site layer. Under any
# other site's name they would run Careysburg's locations and health record numbers there.
[[ "$SITE" == careysburg ]] || { echo "refusing: builds of main carry Careysburg's content only, so they cannot be published for '$SITE'" >&2; exit 2; }

# Prints the digest of an image, or nothing when the registry has no such tag or repository.
# Any other failure stops the run: a network error must not read as "not published yet".
digest_of() {
  local out
  if out="$(docker buildx imagetools inspect "$1" --format '{{.Manifest.Digest}}' 2>&1)"; then
    printf '%s\n' "$out"
  elif grep -qiE 'not found|manifest unknown|insufficient_scope|repository does not exist' <<<"$out"; then
    return 0   # insufficient_scope is Docker Hub's answer for a repository nobody has pushed to
  else
    echo "cannot read $1: $out" >&2
    return 1
  fi
}

pairs=("liberia-emr-backend liberia-emr-backend-$SITE" "liberia-emr-frontend liberia-emr-frontend-$SITE")
# Central runs the same version as the facilities that sync to it. main already publishes its
# backend and frontend under their own names.
central="$("$ROOT/scripts/build/image-refs.sh" --site central --role site)"
shared="$("$ROOT/scripts/build/image-refs.sh" --role shared)"
for name in $central $shared; do pairs+=("$name $name"); done

# Look at every image first, so a missing or taken one stops the run with nothing pushed.
todo=()
bad=0
for pair in "${pairs[@]}"; do
  read -r from to <<<"$pair"
  want="$(digest_of "$REGISTRY/$from:$BUILD")"
  have="$(digest_of "$REGISTRY/$to:$VERSION")"
  if [[ -z "$want" ]]; then
    echo "MISSING  $REGISTRY/$from:$BUILD" >&2; bad=1
  elif [[ -z "$have" ]]; then
    todo+=("$from $to $want")
  elif [[ "$have" == "$want" ]]; then
    echo "already published: $REGISTRY/$to:$VERSION"
  else
    echo "TAKEN    $REGISTRY/$to:$VERSION is another build ($have)" >&2; bad=1
  fi
done
(( bad == 0 )) || { echo "refusing: nothing was pushed. Use a build main published, or the next version number" >&2; exit 1; }

for item in ${todo[@]+"${todo[@]}"}; do
  read -r from to want <<<"$item"
  if [[ "$DRY_RUN" == true ]]; then
    echo "would publish $REGISTRY/$to:$VERSION ($want)"
    continue
  fi
  # By digest, so what was checked above is what gets the version.
  docker buildx imagetools create -t "$REGISTRY/$to:$VERSION" "$REGISTRY/$from@$want" >/dev/null
  have="$(digest_of "$REGISTRY/$to:$VERSION")"
  [[ "$have" == "$want" ]] || { echo "$REGISTRY/$to:$VERSION is '$have', expected $want" >&2; exit 1; }
  echo "published $REGISTRY/$to:$VERSION ($want)"
done
