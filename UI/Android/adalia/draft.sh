#!/bin/bash
#
# Makes a draft of a release with a signed APK of Adalia, in the place of older drafts:
#
#   UI/Android/adalia/draft.sh <signed APK>
#
# Fails if another key signed the last release, as Android wouldn't install this one over it.

set -euo pipefail

APK=$1
DIRECTORY=$(cd "$(dirname "$0")" && pwd)
TAG="adalia-$VERSION"
TOOLS=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)

certificates() {
    "$TOOLS/apksigner" verify --print-certs "$1" | sed -n 's/.*certificate SHA-256 digest: *\([0-9a-f]\{64\}\).*/\1/p' | sort -u
}

RELEASES=$(gh api "repos/$GITHUB_REPOSITORY/releases?per_page=100")
PREVIOUS_TAG=$(jq -r '[.[] | select((.draft | not) and (.tag_name | startswith("adalia-")))] | sort_by(.published_at) | last | .tag_name // empty' <<< "$RELEASES")
CERTIFICATES=$(certificates "$APK")
[ -n "$CERTIFICATES" ]
if [ -n "$PREVIOUS_TAG" ]; then
    PREVIOUS=$(mktemp -d)
    gh release download "$PREVIOUS_TAG" --repo "$GITHUB_REPOSITORY" --pattern '*-arm64-v8a.apk' --dir "$PREVIOUS"
    if [ "$(certificates "$PREVIOUS"/*.apk)" != "$CERTIFICATES" ]; then
        echo "::error::Another key signed $PREVIOUS_TAG, so Android wouldn't install this APK over it."
        exit 1
    fi
fi

# Nobody but the repository's owners saw these.
for id in $(jq -r '.[] | select(.draft and (.tag_name | startswith("adalia-"))) | .id' <<< "$RELEASES"); do
    gh api --method DELETE "repos/$GITHUB_REPOSITORY/releases/$id"
done

VEDALIA=$(sed -n 's/^version=//p' "$DIRECTORY/../version.properties")
SHA256=$(sha256sum "$APK" | cut -d' ' -f1)
{
    echo "Adalia is an unofficial version of [Vedalia](https://github.com/kleops9/ladybird-android), the Android port of [Ladybird](https://ladybird.org). It's experimental: don't use it for anything sensitive."
    echo
    echo "**Based on:** Vedalia $VEDALIA"
    echo
    echo "**Changes since Vedalia $VEDALIA:**"
    echo
    sed -n '/^## Unreleased/,/^## /{/^## /d;p}' "$DIRECTORY/../CHANGELOG.md" | sed -e '/./,$!d'
    echo
    echo "**APK:** \`$(basename "$APK")\` (arm64-v8a, Android 11 or later)  "
    echo "**SHA-256:** \`$SHA256\`"
} > notes.md

gh release create "$TAG" --repo "$GITHUB_REPOSITORY" --draft --prerelease --target "$GITHUB_SHA" \
    --title "Adalia $VERSION" --notes-file notes.md "$APK"
{
    echo "# Try the draft of Adalia $VERSION"
    echo
    echo "It's under [Releases]($GITHUB_SERVER_URL/$GITHUB_REPOSITORY/releases), and isn't public. Install its APK on a phone. If it works, edit the draft there and publish it. If it doesn't, delete it."
} >> "$GITHUB_STEP_SUMMARY"
