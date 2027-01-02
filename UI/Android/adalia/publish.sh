#!/bin/bash
#
# Publishes a signed APK of Adalia as a release on GitHub, and deletes older drafts. What's in NOTES goes above the list of
# changes. With DRAFT=true, it's a draft, which only the repository's owners see:
#
#   UI/Android/adalia/publish.sh <signed APK>
#
# Fails if another key signed the last release, or if that has the same version code or a higher one, as Android wouldn't
# install this one over it, and apps that look for updates wouldn't offer it.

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
version_code() {
    "$TOOLS/aapt2" dump badging "$1" | sed -n "1s/.* versionCode='\([0-9]*\)'.*/\1/p"
}

CERTIFICATES=$(certificates "$APK")
[ -n "$CERTIFICATES" ]
if [ -n "$PREVIOUS_TAG" ]; then
    PREVIOUS=$(mktemp -d)
    gh release download "$PREVIOUS_TAG" --repo "$GITHUB_REPOSITORY" --pattern '*-arm64-v8a.apk' --dir "$PREVIOUS"
    if [ "$(certificates "$PREVIOUS"/*.apk)" != "$CERTIFICATES" ]; then
        echo "::error::Another key signed $PREVIOUS_TAG, so Android wouldn't install this APK over it."
        exit 1
    fi
    CODE=$(version_code "$APK")
    PREVIOUS_CODE=$(version_code "$PREVIOUS"/*.apk)
    if ! [ "$CODE" -gt "$PREVIOUS_CODE" ]; then
        echo "::error::The version code $CODE isn't higher than $PREVIOUS_CODE, which $PREVIOUS_TAG has. Release a newer run."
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
    if [ -n "${NOTES:-}" ]; then
        printf '%s\n\n' "$NOTES"
    fi
    echo "**Based on:** Vedalia $VEDALIA"
    echo
    echo "**Changes since Vedalia $VEDALIA:**"
    echo
    sed -n '/^## Unreleased/,/^## /{/^## /d;p}' "$DIRECTORY/../CHANGELOG.md" | sed -e '/./,$!d'
    echo
    echo "**APK:** \`$(basename "$APK")\` (arm64-v8a, Android 11 or later)  "
    echo "**SHA-256:** \`$SHA256\`"
} > notes.md

# Not a pre-release, though it's alpha software: Obtainium and Zapstore leave those out unless they're told otherwise.
OPTIONS=(--latest)
if [ "${DRAFT:-false}" = true ]; then
    OPTIONS=(--draft)
fi
URL=$(gh release create "$TAG" --repo "$GITHUB_REPOSITORY" "${OPTIONS[@]}" --target "$GITHUB_SHA" \
    --title "Adalia $VERSION" --notes-file notes.md "$APK")
{
    echo "# [Adalia $VERSION]($URL)"
    echo
    echo "Signed by the certificate with the SHA-256 \`$CERTIFICATES\`."
} >> "$GITHUB_STEP_SUMMARY"
echo "Published $URL, signed by $CERTIFICATES"
