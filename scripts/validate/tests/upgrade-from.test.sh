#!/usr/bin/env bash
# Tests for scripts/release/upgrade-from.sh, and for the parts of the upgrade scripts that can be
# checked without Docker: which images run-upgrade.sh starts, and what run-clean-install.sh says
# about a missing concept class. A stand-in for docker answers as a healthy stack would. Works on
# a copy, so a stack left up in this checkout is untouched.
set -euo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
unset REGISTRY LIBERIAEMR_SITE LIBERIAEMR_VERSION FROM_REPO
export CLEAN_INSTALL_CAFFEINATED=1
failed=0
ok()  { echo "ok   [$1]"; }
bad() { echo "FAIL [$1]: $2"; failed=1; }

# --- Which release to upgrade from -------------------------------------------------------------
FIRST=hub/liberia-emr-backend-careysburg:1.0.1
git init -q "$work/repo"
git -C "$work/repo" -c user.name=t -c user.email=t@example.org commit -q --allow-empty -m one
pick() { # <version> [tag...]: prints the image chosen, or refused:<exit code>
  local version="$1" out rc=0; shift
  git -C "$work/repo" tag --list | while read -r t; do git -C "$work/repo" tag -d "$t" >/dev/null; done
  for t in "$@"; do git -C "$work/repo" tag "$t"; done
  out="$(UPGRADE_FROM_ROOT="${PICK_ROOT:-$work/repo}" "$REPO/scripts/release/upgrade-from.sh" --version "$version" \
    --registry ghcr --site careysburg --first-release-from "$FIRST" 2>/dev/null)" || rc=$?
  if (( rc )); then echo "refused:$rc"; else echo "$out"; fi
}
check() { # <name> <expected> <version> [tag...]
  local name="$1" want="$2" got; shift 2
  got="$(pick "$@")"
  if [[ "$got" == "$want" ]]; then ok "$name"; else bad "$name" "got '$got', expected '$want'"; fi
}
image=ghcr/liberia-emr-backend-careysburg
check "the tag being released is not its own previous"  "$image:1.1.0" 1.2.0  1.1.0 1.2.0
check "the version is not tagged yet (a manual run)"    "$image:1.1.0" 1.2.0  1.0.2 1.1.0
check "versions compare as numbers"                     "$image:1.9.0" 1.10.0 1.2.0 1.9.0 1.10.0
check "a patch to an older line ignores newer releases" "$image:1.1.0" 1.1.1  1.1.0 1.1.1 1.2.0 2.0.0
check "prereleases are not releases"                    "$image:1.1.0" 1.2.0  1.1.0 1.2.0-rc.1 1.1.5-rc.2 1.2.0
check "module and v-prefixed tags are not releases"     "$FIRST"       1.1.0  liberiaemr-1.0.0 v1.0.5 1.1.0
check "the first release uses the version published for facilities" "$FIRST"       1.1.0  1.1.0
check "only a prerelease before it: still the first"    "$FIRST"       1.1.0  1.1.0-rc.1 1.1.0
check "the first release cannot reuse that version"     refused:1      1.0.1  1.0.1
check "the first release cannot be lower than it"       refused:1      1.0.0  1.0.0
check "a prerelease is not releasable"                  refused:2      1.2.0-rc.1 1.1.0
check "an empty version is refused"                     refused:2      ""     1.1.0
git clone -q --depth 1 "file://$work/repo" "$work/shallow"
PICK_ROOT="$work/shallow" check "a shallow checkout is refused, not called a first release" refused:1 1.2.0 1.1.0 1.2.0

# --- The upgrade scripts, with a stand-in for docker -------------------------------------------
tree="$work/tree"
vars=content-packages/content-common/configuration/variables.properties
mkdir -p "$tree/qa/upgrade" "$tree/$(dirname "$vars")" "$work/bin"
cp "$REPO"/qa/upgrade/run-*.sh "$tree/qa/upgrade/"
cp "$REPO/$vars" "$tree/$vars"
class_row() { printf '%s\t%s\n' "$(sed -n "s/^var\.conceptclass\.$1\.uuid=//p" "$REPO/$vars")" "$2"; }
{ class_row program Program; class_row workflow Workflow; class_row state State; } > "$work/all-classes"

cat > "$work/bin/docker" <<'FAKE'
#!/usr/bin/env bash
echo "$*" >> "$FAKE_DIR/calls"
stdin=""
case "$*" in *' sh -c mariadb'*) stdin="$(cat)" ;; esac
case "$*" in
  *' up -d '*backend*)
    prev=""; for a in "$@"; do [[ "$prev" == --env-file ]] && env_file="$a"; prev="$a"; done
    # As compose does: a value in the shell wins over the env file.
    shell_registry="${REGISTRY:-}" shell_site="${LIBERIAEMR_SITE:-}" shell_version="${LIBERIAEMR_VERSION:-}"
    . "$env_file"
    REGISTRY="${shell_registry:-$REGISTRY}" LIBERIAEMR_SITE="${shell_site:-$LIBERIAEMR_SITE}"
    LIBERIAEMR_VERSION="${shell_version:-$LIBERIAEMR_VERSION}"
    echo "$REGISTRY/liberia-emr-backend${LIBERIAEMR_SITE:+-$LIBERIAEMR_SITE}:$LIBERIAEMR_VERSION" >> "$FAKE_DIR/started" ;;
  *'pull -q'*|'image inspect'*) [[ "$*" != *unpublished* ]] ;;
  *' logs'*backend*) echo "Server startup in 1 ms" ;;
  *'concepts/*.csv'*) echo "00000000-0000-4000-8000-000000000001,,A concept" ;;
  *'from openmrs.concept_class'*) cat "$FAKE_DIR/classes" ;;
  *location_tag_map*) echo "5 5 5" ;;
  *order_frequency*) echo "0:5" ;;
  *' sh -c mariadb'*) case "$stdin" in *openconceptlab_import*) echo 0 ;; *) printf 'count\tpatients\t3\n' ;; esac ;;
esac
FAKE
chmod +x "$work/bin/docker"
export FAKE_DIR="$work"

run() { # <script> [args]: sets out and rc
  rm -f "$work/calls" "$work/started"; touch "$work/calls" "$work/started"
  rc=0; out="$(PATH="$work/bin:$PATH" bash "$tree/qa/upgrade/$1" "${@:2}" 2>&1)" || rc=$?
}

cp "$work/all-classes" "$work/classes"
run run-clean-install.sh --version 0.0.0-ci --no-frontend
if (( rc == 0 )); then ok "clean install passes with all three classes"; else bad "clean install passes with all three classes" "$out"; fi

for name in Program Workflow State; do
  grep -v "$name" "$work/all-classes" > "$work/classes"
  run run-clean-install.sh --version 0.0.0-ci --no-frontend
  if (( rc == 1 )) && [[ "$(grep -c '^FAIL' <<<"$out")" == 1 && "$out" == *"applied no $name concept class"* ]]; then
    ok "clean install names a missing $name class"
  else bad "clean install names a missing $name class" "exit $rc: $out"; fi
done
sed 's/^[^	]*\(	State\)$/00000000-0000-4000-8000-000000000002\1/' "$work/all-classes" > "$work/classes"
run run-clean-install.sh --version 0.0.0-ci --no-frontend
if (( rc == 1 )) && [[ "$out" == *"another uuid: 00000000-0000-4000-8000-000000000002"* ]]; then
  ok "clean install refuses a class under another uuid"
else bad "clean install refuses a class under another uuid" "exit $rc: $out"; fi
cp "$work/all-classes" "$work/classes"

started() { # <name> <expected images, space separated>
  local got; got="$(paste -sd' ' - < "$work/started")"
  if (( rc == 0 )) && [[ "$got" == "$2" ]]; then ok "$1"; else bad "$1" "exit $rc, started '$got': $out"; fi
}
export REGISTRY=ghcr LIBERIAEMR_VERSION=9.9.9   # what a release job or a developer's shell may set
run run-upgrade.sh --from-image "$FIRST" --to 1.1.0-rc.7 --site careysburg
started "a release upgrades to the site's candidate image" "$FIRST ghcr/liberia-emr-backend-careysburg:1.1.0-rc.7"
unset REGISTRY LIBERIAEMR_VERSION
run run-upgrade.sh --from-image intellisoftdev/liberia-emr-backend:abc --to 0.0.0-ci
started "the pull request job keeps the unsuffixed images" "intellisoftdev/liberia-emr-backend:abc intellisoftdev/liberia-emr-backend:0.0.0-ci"

refused() { # <name> <exit code> <text>
  if (( rc == $2 )) && [[ "$out" == *"$3"* ]]; then ok "$1"; else bad "$1" "exit $rc: $out"; fi
}
echo keep > "$tree/qa/upgrade/clean-install.env"
run run-upgrade.sh --from-image a/liberia-emr-backend:1.1.0 --to 1.1.0
refused "identical versions are refused" 2 "nothing would be upgraded"
if [[ -f "$tree/qa/upgrade/clean-install.env" && ! -s "$work/calls" ]]; then ok "a refusal leaves a running stack alone"
else bad "a refusal leaves a running stack alone" "$(cat "$work/calls")"; fi
rm -f "$tree/qa/upgrade/clean-install.env"
run run-upgrade.sh --from-image a/liberia-emr-backend:1.1.0
refused "no --to is refused" 2 "--to <version> is required"
run run-upgrade.sh --from-image a/liberia-emr-backend:unpublished --to 1.1.0
refused "an unpublished previous release is explained" 1 "delete that git tag"
exit $failed
