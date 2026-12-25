#!/bin/sh
#
# Makes a release of Ladybird for Android:
#
#   UI/Android/release.sh <version> [--publish | --publish-prerelease]
#
# 1. Checks that the tree is clean, that CHANGELOG.md has notes under "## Unreleased", and that the store listing's
#    changelog made from them stays within 400 characters (F-Droid shows 500). If it doesn't, write a shorter one in
#    fastlane/metadata/android/en-US/changelogs/<version code>.txt and commit it: the script then takes that one.
# 2. Updates the list of Certificate Transparency's logs (update-ct-logs.py), which expires 70 days after it's made.
# 3. Turns those notes into the section of <version> and, without a written one, the store listing's changelog, sets
#    the version in version.properties, commits all of that, and tags the commit v<version>.
# 4. Builds the native code (build-native.sh) and a release APK, Build/release/Vedalia-<version>-arm64-v8a.apk.
# 5. With --publish, pushes the commit and the tag, and makes a GitHub release with the APK and the version's notes.
#    Then it updates the F-Droid repository (fdroid-repo.sh), if this computer has one.
#    With --publish-prerelease, it makes a GitHub prerelease instead, which stays out of the F-Droid repository.
#
# The workflow release.yml takes the same steps one at a time. Each but the first works on the version in
# version.properties:
#
#   UI/Android/release.sh prepare <version>            Steps 1 to 3, but without the tag: the commit is for a pull request
#   UI/Android/release.sh notes                        Prints the version's notes, and those of versions never published
#   UI/Android/release.sh build                        Builds Build/release/Vedalia-<version>-arm64-v8a-unsigned.apk
#   UI/Android/release.sh sign <unsigned APK>          Aligns and signs it, as Build/release/Vedalia-<version>-arm64-v8a.apk
#   UI/Android/release.sh draft                        Attaches the signed APK to a draft release, which isn't public
#   UI/Android/release.sh publish <SHA-256 of the APK> Tags the commit, and makes the draft a prerelease
#
# The APK is signed with the key that LADYBIRD_KEYSTORE names (see build.gradle.kts). The script reads those variables
# from ~/.config/ladybird-android/signing.env, or the file LADYBIRD_SIGNING_ENV names, if there's one. Without a key,
# it's signed with the Android SDK's development key, which only installs over builds signed with the same key.
#
# Versions are major.minor.patch, with a fourth number for a fix between two of them, such as 0.3.3.1. They stay below
# 1.0 while the port is in alpha.

set -e

usage() {
    echo "usage: $0 <major.minor.patch[.fix]> [--publish | --publish-prerelease]" >&2
    echo "       $0 prepare <version> | notes | build | sign <unsigned APK> | draft | publish <SHA-256>" >&2
    exit 1
}

STEP=all
case "$1" in
    prepare | notes | build | sign | draft | publish) STEP=$1; shift ;;
esac
ARGUMENT=$1
PUBLISH=no
PRERELEASE=no
if [ "$STEP" = all ]; then
    case "$2" in
        "") ;;
        --publish) PUBLISH=yes ;;
        --publish-prerelease) PUBLISH=yes PRERELEASE=yes ;;
        *) usage ;;
    esac
fi

SCRIPT_DIR=$(cd "$(dirname "$0")" && pwd)
SOURCE_DIR=$(cd "$SCRIPT_DIR/../.." && pwd)
CHANGELOG="$SCRIPT_DIR/CHANGELOG.md"
ABI=arm64-v8a
APP_ID=org.unllock.ladybird
# Named for gh, which can otherwise take upstream for the repository that releases go to.
GITHUB_REPO=kleops9/ladybird-android
ANDROID_HOME=${ANDROID_HOME:-$HOME/Android/Sdk}

case "$STEP" in
    all | prepare)
        VERSION=$ARGUMENT
        echo "$VERSION" | grep -qE '^[0-9]+\.[0-9]+\.[0-9]+(\.[0-9]+)?$' || usage
        ;;
    *) VERSION=$(sed -n 's/^version=//p' "$SCRIPT_DIR/version.properties") ;;
esac
TAG="v$VERSION"
APK="$SOURCE_DIR/Build/release/Vedalia-$VERSION-$ABI.apk"
UNSIGNED_APK="$SOURCE_DIR/Build/release/Vedalia-$VERSION-$ABI-unsigned.apk"
VERSION_CODE=$(echo "$VERSION" | awk -F. '{ print $1 * 100000000 + $2 * 100000 + $3 * 100 + $4 }')
if [ "$STEP" = sign ]; then
    [ -f "$ARGUMENT" ] || usage
    # The script goes to the source directory next.
    SIGN_INPUT=$(cd "$(dirname "$ARGUMENT")" && pwd)/$(basename "$ARGUMENT")
fi
cd "$SOURCE_DIR"

build_tool() {
    echo "$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)/$1"
}

prepare() {
    if [ -n "$(git status --porcelain)" ]; then
        echo "The tree has changes that aren't committed." >&2
        exit 1
    fi
    if git rev-parse -q --verify "refs/tags/$TAG" >/dev/null; then
        echo "$TAG exists already." >&2
        exit 1
    fi
    NOTES=$(sed -n '/^## Unreleased/,/^## /{/^## /d;p}' "$CHANGELOG" | sed -e '/./,$!d')
    if [ -z "$(echo "$NOTES" | tr -d '[:space:]')" ]; then
        echo "CHANGELOG.md has no notes under \"## Unreleased\"." >&2
        exit 1
    fi
    # The store listing's changelog is plain text, and F-Droid shows 500 characters of it. It's made from the notes,
    # unless one was written for the version beforehand, and it has to stay within 400 characters, so that F-Droid shows
    # it all.
    STORE_CHANGELOG="$SCRIPT_DIR/fastlane/metadata/android/en-US/changelogs/$VERSION_CODE.txt"
    if [ -f "$STORE_CHANGELOG" ]; then
        STORE_NOTES=$(cat "$STORE_CHANGELOG")
    else
        STORE_NOTES=$(echo "$NOTES" | sed -e '/^### /d' -e 's/`//g' -e 's/\[\([^]]*\)\]([^)]*)/\1/g' | cat -s |
            sed -e '/./,$!d')
    fi
    STORE_LENGTH=$(printf '%s\n' "$STORE_NOTES" | LC_ALL=C.UTF-8 wc -m)
    if [ "$STORE_LENGTH" -gt 400 ]; then
        echo "The store listing's changelog would be $STORE_LENGTH characters, and F-Droid shows 500 of them." >&2
        echo "Write one of 400 at most in $STORE_CHANGELOG, and commit it." >&2
        exit 1
    fi

    # Before anything else changes, as this needs the network.
    "$SCRIPT_DIR/update-ct-logs.py"

    # The notes become the section of the version, under a new, empty "Unreleased".
    DATE=$(date +%Y-%m-%d)
    sed -i "s/^## Unreleased$/## Unreleased\n\n## $VERSION ($DATE)/" "$CHANGELOG"
    sed -i "s/^version=.*/version=$VERSION/" "$SCRIPT_DIR/version.properties"
    printf '%s\n' "$STORE_NOTES" > "$STORE_CHANGELOG"
    git add "$CHANGELOG" "$SCRIPT_DIR/version.properties" "$STORE_CHANGELOG" "$SCRIPT_DIR/src/main/res/raw/ct_logs.cnf"
    git commit -q -m "Android: Release $VERSION"
}

# The notes of the version. A version whose draft was rejected has a section in the changelog too, but nobody got it, so
# its notes follow under its own heading.
print_notes() {
    { git tag --list 'v*'; git ls-remote --tags "https://github.com/$GITHUB_REPO.git" 'refs/tags/v*' 2>/dev/null; } |
        sed -e 's/^.*refs\/tags\///' -e 's/\^{}$//' | sort -u |
        awk -v version="$VERSION" '
            NR == FNR { tagged[$1] = 1; next }
            /^## / {
                if (printing && ("v" $2) in tagged)
                    exit
                if ($2 == version) {
                    printing = 1
                    next
                }
            }
            printing { print }
        ' - "$CHANGELOG" | sed -e '/./,$!d'
}

# Gradle never gets the key: it leaves the APK unsigned, and sign_apk signs it.
build_apk() {
    "$SCRIPT_DIR/build-native.sh" "$ABI"
    BUILD_DIR=${LADYBIRD_ANDROID_BUILD_DIR:-$SOURCE_DIR/Build/android-$ABI}
    (cd "$SCRIPT_DIR" && env -u LADYBIRD_KEYSTORE -u LADYBIRD_KEYSTORE_PASSWORD -u LADYBIRD_KEY_ALIAS \
        -u LADYBIRD_KEY_PASSWORD ./gradlew -q assembleRelease "-PladybirdNativeBuildDir=$BUILD_DIR")
    # Gradle leaves the APK in build/outputs, or in build/intermediates when Android Studio's options are passed on.
    # shellcheck disable=SC2012
    GRADLE_APK=$(ls -t "$SCRIPT_DIR"/build/outputs/apk/release/Ladybird-release-unsigned.apk \
        "$SCRIPT_DIR"/build/intermediates/apk/release/Ladybird-release-unsigned.apk 2>/dev/null | head -1)
    mkdir -p Build/release
    cp "$GRADLE_APK" "$UNSIGNED_APK"
}

sign_apk() {
    mkdir -p Build/release
    # Zopfli compresses what Gradle compressed again, which makes the APK about 2.5 MB smaller and takes minutes.
    echo "Compressing the APK with Zopfli..."
    "$(build_tool zipalign)" -f -P 16 -z 4 "$1" "$APK.aligned"
    if [ -n "$LADYBIRD_KEYSTORE" ]; then
        # As in build.gradle.kts, the key's password is the keystore's unless it has its own.
        KEY_PASSWORD_VARIABLE=LADYBIRD_KEY_PASSWORD
        [ -n "$LADYBIRD_KEY_PASSWORD" ] || KEY_PASSWORD_VARIABLE=LADYBIRD_KEYSTORE_PASSWORD
        "$(build_tool apksigner)" sign --ks "$LADYBIRD_KEYSTORE" --ks-pass env:LADYBIRD_KEYSTORE_PASSWORD \
            --ks-key-alias "$LADYBIRD_KEY_ALIAS" --key-pass "env:$KEY_PASSWORD_VARIABLE" --out "$APK" "$APK.aligned"
    else
        echo "warning: LADYBIRD_KEYSTORE isn't set, so the APK is signed with the development key." >&2
        "$(build_tool apksigner)" sign --ks "$HOME/.android/debug.keystore" --ks-pass pass:android \
            --key-pass pass:android --ks-key-alias androiddebugkey --out "$APK" "$APK.aligned"
    fi
    rm -f "$APK.aligned" "$APK.idsig"
    # build.gradle.kts keeps other ABIs out of release APKs, such as an x86_64 build for the emulator in build/helpers.
    # This checks that it did, before anything is published.
    OTHER_ABIS=$(unzip -Z1 "$APK" 'lib/*' | cut -d/ -f2 | sort -u | grep -vx "$ABI" || true)
    if [ -n "$OTHER_ABIS" ] || ! unzip -Z1 "$APK" "lib/$ABI/libladybird.so" >/dev/null 2>&1; then
        echo "$APK should hold the libraries of $ABI and no others, but it has:" $(unzip -Z1 "$APK" 'lib/*' | cut -d/ -f2 | sort -u) >&2
        rm -f "$APK"
        exit 1
    fi
    SHA256=$(sha256sum "$APK" | cut -d' ' -f1)
    echo "$APK"
    echo "SHA-256: $SHA256"
}

# Writes the text of the GitHub release to Build/release/notes-<version>.md.
write_release_text() {
    printf '%s\n\n**APK:** `%s` (arm64-v8a, Android 11 or later)  \n**SHA-256:** `%s`\n' \
        "$NOTES" "$(basename "$APK")" "$SHA256" > "Build/release/notes-$VERSION.md"
}

# The SHA-256 of the certificates that an APK is signed with. apksigner fails for one whose signature is wrong.
certificates() {
    CERTIFICATES=$("$(build_tool apksigner)" verify --print-certs "$1") || return 1
    echo "$CERTIFICATES" | sed -n 's/.*certificate SHA-256 digest: *\([0-9a-f]\{64\}\).*/\1/p' | sort -u
}

# Checks that the APK is the version it's called, and that Android installs it over the newest one on GitHub, which it
# only does if the same key signed both.
check_apk() {
    BADGING=$("$(build_tool aapt2)" dump badging "$APK" | sed -n 1p)
    EXPECTED="package: name='$APP_ID' versionCode='$VERSION_CODE' versionName='$VERSION'"
    case "$BADGING" in
        "$EXPECTED"*) ;;
        *)
            echo "The APK should be $EXPECTED, but it is $BADGING" >&2
            exit 1
            ;;
    esac
    PREVIOUS_TAG=$(gh api "repos/$GITHUB_REPO/releases?per_page=100" --jq '.[] | select(.draft | not) | .tag_name' | sort -V | tail -1)
    PREVIOUS_DIR=$(mktemp -d)
    gh release download "$PREVIOUS_TAG" --repo "$GITHUB_REPO" --pattern "*-$ABI.apk" --dir "$PREVIOUS_DIR"
    PREVIOUS_CERTIFICATES=$(certificates "$PREVIOUS_DIR"/*.apk)
    NEW_CERTIFICATES=$(certificates "$APK")
    rm -rf "$PREVIOUS_DIR"
    if [ -z "$NEW_CERTIFICATES" ] || [ "$NEW_CERTIFICATES" != "$PREVIOUS_CERTIFICATES" ]; then
        echo "The APK isn't signed with the key of $PREVIOUS_TAG, so Android wouldn't install it over that one." >&2
        echo "Its certificate:   $NEW_CERTIFICATES" >&2
        echo "$PREVIOUS_TAG's certificate: $PREVIOUS_CERTIFICATES" >&2
        exit 1
    fi
    echo "Signed with the same key as $PREVIOUS_TAG."
}

# The ids of the version's drafts. Only people who can push to the repository see drafts.
draft_ids() {
    gh api "repos/$GITHUB_REPO/releases?per_page=100" --jq ".[] | select(.draft and .tag_name == \"$TAG\") | .id"
}

# The commit that the version's tag on GitHub names, or nothing if it has none.
tagged_commit() {
    git ls-remote --tags "https://github.com/$GITHUB_REPO.git" "refs/tags/$TAG" "refs/tags/$TAG^{}" | tail -1 | cut -f1
}

make_draft() {
    if [ -n "$(tagged_commit)" ]; then
        echo "$TAG is on GitHub already." >&2
        exit 1
    fi
    check_apk
    SHA256=$(sha256sum "$APK" | cut -d' ' -f1)
    NOTES=$(print_notes)
    write_release_text
    # One that an earlier run of this left.
    for id in $(draft_ids); do
        gh api --method DELETE "repos/$GITHUB_REPO/releases/$id"
    done
    # The draft names the branch and not the commit: GitHub refuses a workflow's token a release for a commit whose
    # workflows differ from the branch's by then. The tag, which publishing makes first, names the commit.
    gh release create "$TAG" --repo "$GITHUB_REPO" --draft --prerelease --target android \
        --title "Vedalia (Ladybird) $VERSION" --notes-file "Build/release/notes-$VERSION.md" "$APK"
}

# Publishes the draft's APK as it is. RELEASE_TAG_REMOTE names the remote to push the tag to, if it isn't origin.
publish_draft() {
    echo "$ARGUMENT" | grep -qE '^[0-9a-f]{64}$' || usage
    ID=$(draft_ids)
    if [ "$(echo "$ID" | wc -w)" != 1 ]; then
        echo "There should be one draft of $TAG on GitHub, but there are $(echo "$ID" | wc -w)." >&2
        exit 1
    fi
    ASSETS=$(gh api "repos/$GITHUB_REPO/releases/$ID" --jq '.assets[] | "\(.id) \(.name)"')
    if [ "$(echo "$ASSETS" | cut -d' ' -f2-)" != "$(basename "$APK")" ]; then
        echo "The draft should have $(basename "$APK") and nothing else, but it has: $ASSETS" >&2
        exit 1
    fi
    DOWNLOADED=$(mktemp)
    gh api -H "Accept: application/octet-stream" "repos/$GITHUB_REPO/releases/assets/${ASSETS%% *}" > "$DOWNLOADED"
    SHA256=$(sha256sum "$DOWNLOADED" | cut -d' ' -f1)
    rm -f "$DOWNLOADED"
    if [ "$SHA256" != "$ARGUMENT" ]; then
        echo "The draft's APK has the SHA-256 $SHA256, and not $ARGUMENT." >&2
        exit 1
    fi

    COMMIT=$(git rev-parse HEAD)
    TAGGED=$(tagged_commit)
    if [ -z "$TAGGED" ]; then
        git tag -f -a "$TAG" -m "Vedalia (Ladybird) $VERSION" "$COMMIT"
        git push "${RELEASE_TAG_REMOTE:-origin}" "refs/tags/$TAG"
    elif [ "$TAGGED" != "$COMMIT" ]; then
        echo "$TAG is on GitHub already, for $TAGGED and not $COMMIT." >&2
        exit 1
    fi
    gh api --method PATCH "repos/$GITHUB_REPO/releases/$ID" -f "tag_name=$TAG" -f target_commitish=android \
        -F draft=false -F prerelease=true -f make_latest=false --jq .html_url
}

if [ "$STEP" = all ] || [ "$STEP" = sign ]; then
    SIGNING_ENV=${LADYBIRD_SIGNING_ENV:-$HOME/.config/ladybird-android/signing.env}
    # shellcheck disable=SC1090
    [ -f "$SIGNING_ENV" ] && . "$SIGNING_ENV"
fi

case "$STEP" in
    prepare)
        prepare
        echo "Committed $VERSION. Once its pull request is merged into android, release.yml makes the release."
        ;;
    notes) print_notes ;;
    build)
        build_apk
        echo "$UNSIGNED_APK"
        ;;
    sign) sign_apk "$SIGN_INPUT" ;;
    draft) make_draft ;;
    publish) publish_draft ;;
    all)
        prepare
        git tag -a "$TAG" -m "Vedalia (Ladybird) $VERSION"
        echo "Tagged $TAG."
        build_apk
        sign_apk "$UNSIGNED_APK"
        rm -f "$UNSIGNED_APK"
        if [ "$PUBLISH" = yes ]; then
            git push origin HEAD "$TAG"
            write_release_text
            KIND=--latest
            [ "$PRERELEASE" = yes ] && KIND=--prerelease
            gh release create "$TAG" --repo "$GITHUB_REPO" --target android --verify-tag "$KIND" --title "Vedalia (Ladybird) $VERSION" \
                --notes-file "Build/release/notes-$VERSION.md" "$APK"
            if [ "$PRERELEASE" = no ] && [ -f "${LADYBIRD_FDROID_DIR:-$HOME/.config/ladybird-android/fdroid}/config.yml" ]; then
                "$SCRIPT_DIR/fdroid-repo.sh" --publish
            fi
        fi
        ;;
esac
