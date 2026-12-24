#!/bin/bash

# build.gradle.kts
BUILD_GRADLE_FILENAME="app/build.gradle.kts"

# version name
VERSION_NAME=$(sed -nE 's/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"([^"]+)".*/\1/p' "${BUILD_GRADLE_FILENAME}" | head -n1)

if [ -z "$VERSION_NAME" ]; then
  echo "Error: Could not find versionName in ${BUILD_GRADLE_FILENAME}"
  exit 1
fi

# Fails when the repo has uncommitted changes to tracked files. Untracked files (changelog_override.txt
# is one) are not part of the build, so they are allowed.
require_clean() {
  if [ -n "$(git status --porcelain --untracked-files=no)" ]; then
    echo "Error: eeremote has uncommitted changes. Commit or stash them before releasing."
    git status --short --untracked-files=no
    exit 1
  fi
}

CHANGELOG_OVERRIDE_FILENAME="changelog_override.txt"

# The GitHub release body is the override file as written
RELEASE_NOTES=""
if [ -f "${CHANGELOG_OVERRIDE_FILENAME}" ]; then
  RELEASE_NOTES=$(cat "${CHANGELOG_OVERRIDE_FILENAME}")
fi

require_changelog() {
  if [ -z "${RELEASE_NOTES}" ]; then
    echo "Error: ${CHANGELOG_OVERRIDE_FILENAME} is missing or empty. It holds the notes of this release."
    exit 1
  fi
}

# Without keystore.properties the release build is signed with the debug key, and still builds.
# scripts/release-github.sh refuses such APKs too, but by then the tag is already pushed.
require_release_key() {
  if [ ! -s "keystore.properties" ]; then
    echo "Error: keystore.properties is missing or empty, so the APKs would be signed with the debug key."
    exit 1
  fi
}

# Section 1: everything before "./gradlew :app:assembleRelease"
1() {
  # Check the release notes and the key before anything gets committed or tagged
  require_changelog
  require_release_key

  if ! git rev-parse --git-dir > /dev/null 2>&1; then
    echo "Error: eeremote is not a git repository."
    exit 1
  fi

  if git rev-parse -q --verify "refs/tags/${VERSION_NAME}" > /dev/null; then
    echo "Error: eeremote already has tag ${VERSION_NAME}. Update versionName in ${BUILD_GRADLE_FILENAME} first."
    exit 1
  fi

  # Commit the versionName bump, unless it was already committed
  if ! git diff --quiet HEAD -- "${BUILD_GRADLE_FILENAME}"; then
    git commit -m "Updated versionName to ${VERSION_NAME}" -- "${BUILD_GRADLE_FILENAME}"
  fi

  # Refuse to tag from a dirty working tree — anything still uncommitted here
  # was not captured by the release commit, so the tag would point at a tree
  # that does not match what actually gets built and released.
  require_clean

  # Creating new tag for the new release, at the current commit
  git tag -a "${VERSION_NAME}" -m "Version ${VERSION_NAME}" || exit 1

  # Push only this tag; the GitHub release is created from it. --tags would also push any other
  # local tags.
  git push origin "refs/tags/${VERSION_NAME}" || exit 1
}

# Section 2: "./gradlew :app:assembleRelease"
2() {
  # Creating the APKs in app/build/outputs/apk/release, copied by the releaseApk task to
  # app/build/outputs/release/EERemote_<versionName>_<abi>.apk
  ./gradlew :app:assembleRelease

  RC="${?}"

  # Check return code, and exit with the return code if it is not zero.
  if [ "${RC}" -ne 0 ]; then
    exit "${RC}"
  fi
}

# Section 3: everything after "./gradlew :app:assembleRelease"
3() {
  require_changelog

  # Build the APKs and upload them to GitHub as a new release
  scripts/release-github.sh "${RELEASE_NOTES}" || exit 1

  # Push the release commit (the versionName bump) to origin
  git push
}

# Dispatch: run all sections in order by default, or an individual section
# when its name is passed as the argument.
case "${1}" in
  1) 1 ;;
  2) 2 ;;
  3) 3 ;;
  ""|all)
    1
    2
    3
    ;;
  *)
    echo "Usage: ${0} [1|2|3|all]"
    exit 1
    ;;
esac
