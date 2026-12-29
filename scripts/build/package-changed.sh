#!/usr/bin/env bash
# Says whether a frontend package differs from its last pre-release on npm.
#
#   scripts/build/package-changed.sh packages/<name>
#
# Prints "changed: <why>" or "unchanged: <why>". It compares the package directory at HEAD with the
# commit npm recorded for the `next` version (gitHead), not with the previous push, so a package
# whose publish failed is still published by the next run. Whenever the comparison is not possible
# the answer is "changed": an extra version is harmless, a missing one is not.
#
# The checkout needs its full history. The packages are public, so npm is asked without a login, and a
# stale token cannot spoil the answer. NPM_BIN replaces npm in the tests.
set -euo pipefail

dir="${1:?usage: $0 packages/<name>}"
name="$(node -p "require(require('path').resolve('$dir', 'package.json')).name")"
published="$("${NPM_BIN:-npm}" view "${name}@next" gitHead --userconfig /dev/null 2>/dev/null || true)"

if [[ ! "$published" =~ ^[0-9a-f]{40}$ ]]; then
  echo "changed: npm has no commit for ${name}@next"
elif ! git cat-file -e "${published}^{commit}" 2>/dev/null; then
  echo "changed: commit ${published:0:8} of ${name}@next is not in this checkout"
elif git diff --quiet "$published" HEAD -- "$dir"; then
  echo "unchanged: same as ${name}@next (${published:0:8})"
else
  echo "changed: differs from ${name}@next (${published:0:8})"
fi
