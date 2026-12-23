#!/usr/bin/env bash
# Puts the analyzer at $ACTION_PATH/target/hls-analyzer.jar for the GitHub Action (action.yml).
#
# When the action is used by its release tag (@v1.2.3), or by the newest release of a major version (@v1), that is
# the jar of the release, if its checksum and its build attestation are right. In every other case (a branch, a commit, this repository's own CI,
# a failed download) it is built from the source that came with the action.
#
#   ACTION_PATH        directory of the action
#   ACTION_REF         what stands after the @
#   ACTION_REPOSITORY  owner/name
#   GH_TOKEN           for reading the attestation, if the GitHub CLI is installed
set -uo pipefail

jar=hls-analyzer.jar

checksum_ok() {
  if command -v sha256sum > /dev/null 2>&1; then
    sha256sum -c "$jar.sha256" > /dev/null 2>&1
  else
    shasum -a 256 -c "$jar.sha256" > /dev/null 2>&1
  fi
}

download() {
  local base="https://github.com/${ACTION_REPOSITORY:?}/releases/download/$ACTION_REF"
  local f
  for f in "$jar" "$jar.sha256"; do
    curl -fsSL --retry 2 --connect-timeout 10 --max-time 120 -o "$f" "$base/$f" || return 1
  done
  checksum_ok || return 1
  # Says that the release workflow of this repository built the jar from this tag.
  if command -v gh > /dev/null 2>&1; then
    gh attestation verify "$jar" --repo "$ACTION_REPOSITORY" --cert-identity \
      "https://github.com/$ACTION_REPOSITORY/.github/workflows/release.yml@refs/tags/$ACTION_REF" \
      > /dev/null 2>&1 || return 1
  fi
}

# v1 is at the same commit as the release it stands for, so pom.xml says which one that is.
if [[ "${ACTION_REF:-}" =~ ^v[0-9]+$ ]]; then
  version=$(sed -n 's:^ *<version>\(.*\)</version>.*:\1:p' "${ACTION_PATH:?}/pom.xml" 2> /dev/null | head -n 1)
  case "$version" in "${ACTION_REF#v}".*) ACTION_REF="v$version" ;; esac
fi

if [[ "${ACTION_REF:-}" =~ ^v[0-9]+\.[0-9]+\.[0-9]+(-rc\.[0-9]+)?$ ]]; then
  mkdir -p "${ACTION_PATH:?}/target" && cd "$ACTION_PATH/target" || exit 2
  # An earlier step of the job may have got it already.
  if { [ -f "$jar" ] && [ -f "$jar.sha256" ] && checksum_ok; } || download; then
    echo "Using the released jar $ACTION_REF"
    exit 0
  fi
  rm -f "$jar" "$jar.sha256"
  echo "::notice::The released jar $ACTION_REF isn't available or couldn't be verified. Building it from source."
fi
exec mvn -B -q -DskipTests -f "${ACTION_PATH:?}/pom.xml" package
