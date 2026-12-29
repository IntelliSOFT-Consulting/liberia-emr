#!/usr/bin/env bash
# Tests for scripts/build/package-changed.sh, in a throwaway repository with a stand-in for npm.
set -euo pipefail

SCRIPT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../build" && pwd)/package-changed.sh"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
cd "$work"
printf '#!/usr/bin/env bash\n[[ "$FAKE_HEAD" == down ]] && exit 1\nprintf "%%s" "$FAKE_HEAD"\n' > fake-npm
chmod +x fake-npm
export NPM_BIN="$work/fake-npm"
git init -q repo && cd repo
commit() { git add -A && git -c user.name=t -c user.email=t@example.org commit -qm "$1" && git rev-parse HEAD; }
mkdir -p packages/a packages/b
echo '{"name":"@x/a"}' > packages/a/package.json
echo '{"name":"@x/b"}' > packages/b/package.json
first="$(commit first)"
echo change > packages/a/index.ts
second="$(commit second)"
echo docs > README.md
commit third >/dev/null

failed=0
check() { # <expected word> <name> <gitHead npm reports> <package>
  local got; got="$(FAKE_HEAD="$3" "$SCRIPT" "packages/$4")"
  if [[ "$got" == "$1:"* ]]; then echo "ok   [$2]"; else echo "FAIL [$2]: $got"; failed=1; fi
}
check changed   "the package changed since its last version"            "$first"  a
check unchanged "only another package changed"                          "$first"  b
check unchanged "only files outside the package changed"                "$second" a
check changed   "never published, or npm recorded no commit"            ""        b
check changed   "npm cannot be reached"                                 down      b
check changed   "the published commit is not in this checkout"          "$(printf '0%.0s' {1..39})1" b
exit $failed
