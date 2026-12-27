#!/bin/bash
#
# Copies the keys that sign releases from this computer to GitHub, for release.yml and weekly-release.yml:
#
#   UI/Android/upload-signing-secrets.sh
#
# Run it yourself, in a terminal. It only prints the names of what it sets, passes the values on through pipes, and
# changes nothing in ~/.config/ladybird-android. Running it again replaces the secrets.
#
# - The environment "sign-draft" gets the key that signs the app, from signing.env and the keystore it names.
# - The environment "fdroid" gets the key that signs the F-Droid repository's index, from fdroid/config.yml and the
#   keystore it names, and a new deploy key that can push to that repository and no other.
# - The environment "publish-prerelease" gets a new deploy key for this repository, which pushes the versions' tags.

# No "bash -x" may print a value.
set +x
set -euo pipefail

GITHUB_REPO=kleops9/ladybird-android
FDROID_REPO=kleops9/ladybird-android-fdroid
CONFIG_DIR="$HOME/.config/ladybird-android"
SIGNING_ENV=${LADYBIRD_SIGNING_ENV:-$CONFIG_DIR/signing.env}
FDROID_DIR=${LADYBIRD_FDROID_DIR:-$CONFIG_DIR/fdroid}

fail() {
    echo "$1" >&2
    exit 1
}

for tool in gh ssh-keygen python3 keytool base64; do
    command -v "$tool" >/dev/null || fail "This needs $tool."
done
python3 -c 'import yaml' 2>/dev/null || fail "This needs Python's yaml module (python3-yaml)."
gh auth status --hostname github.com >/dev/null 2>&1 || fail "Sign in to GitHub first: gh auth login"
[ -f "$SIGNING_ENV" ] || fail "There's no $SIGNING_ENV."
[ -f "$FDROID_DIR/config.yml" ] || fail "There's no $FDROID_DIR/config.yml."

# Without these rules, anyone who can push a branch could read the secrets.
for environment in sign-draft publish-prerelease publish-release fdroid; do
    rules=$(gh api "repos/$GITHUB_REPO/environments/$environment" --jq '[.protection_rules[].type] | join(" ")' 2>/dev/null) ||
        fail "The environment $environment doesn't exist in $GITHUB_REPO."
    branches=$(gh api "repos/$GITHUB_REPO/environments/$environment/deployment-branch-policies" \
        --jq '[.branch_policies[] | "\(.type) \(.name)"] | join(",")' 2>/dev/null || true)
    [ "$branches" = "branch android" ] || fail "The environment $environment should be for the branch android only."
    if [ "$environment" != fdroid ]; then
        case " $rules " in
            *" required_reviewers "*) ;;
            *) fail "The environment $environment should have a required reviewer." ;;
        esac
    fi
done

cat <<'END'
GitHub can't give secrets back. If this computer breaks and you have no other copy, nobody can update the installed
Vedalia again, and people who added the F-Droid repository have to add a new one.

Before you go on, make sure that you have a copy of these, somewhere that isn't this computer and isn't online:

- the app's keystore (ladybird-android-release.jks) and its passwords (signing.env)
- the F-Droid repository's keystore (keystore.p12) and its passwords (config.yml)

END
read -r -p 'Do you have that copy? Type "yes" to go on: ' answer
[ "$answer" = yes ] || fail "Nothing was uploaded."

# Sets a secret to what comes in through the pipe.
set_secret() {
    gh secret set "$2" --env "$1" --repo "$GITHUB_REPO" >/dev/null
    echo "Set $2 in $1."
}

# Everything is read and checked before anything is uploaded. First, the app's key.
# shellcheck disable=SC1090
. "$SIGNING_ENV"
[ -f "${LADYBIRD_KEYSTORE:-}" ] || fail "LADYBIRD_KEYSTORE in $SIGNING_ENV doesn't name a file."
[ -n "${LADYBIRD_KEYSTORE_PASSWORD:-}" ] || fail "$SIGNING_ENV has no LADYBIRD_KEYSTORE_PASSWORD."
[ -n "${LADYBIRD_KEY_ALIAS:-}" ] || fail "$SIGNING_ENV has no LADYBIRD_KEY_ALIAS."
export LADYBIRD_KEYSTORE_PASSWORD
keytool -list -keystore "$LADYBIRD_KEYSTORE" -storepass:env LADYBIRD_KEYSTORE_PASSWORD -alias "$LADYBIRD_KEY_ALIAS" \
    >/dev/null 2>&1 || fail "The password or the alias in $SIGNING_ENV doesn't fit the keystore."

# Then the F-Droid repository's key.
fdroid_setting() {
    python3 -I - "$FDROID_DIR/config.yml" "$1" <<'END'
import os
import sys

import yaml

with open(sys.argv[1]) as file:
    value = yaml.safe_load(file).get(sys.argv[2])
if isinstance(value, dict) and list(value) == ["env"]:
    value = os.environ.get(value["env"])
if not value:
    sys.exit(f"{sys.argv[1]} has no {sys.argv[2]}.")
sys.stdout.write(str(value))
END
}
FDROID_KEYSTORE=$(fdroid_setting keystore)
case "$FDROID_KEYSTORE" in
    /*) ;;
    *) FDROID_KEYSTORE="$FDROID_DIR/$FDROID_KEYSTORE" ;;
esac
[ -f "$FDROID_KEYSTORE" ] || fail "The keystore that $FDROID_DIR/config.yml names doesn't exist."
FDROID_KEYSTORE_PASSWORD=$(fdroid_setting keystorepass)
FDROID_KEY_PASSWORD=$(fdroid_setting keypass)
FDROID_KEY_ALIAS=$(fdroid_setting repo_keyalias)
export FDROID_KEYSTORE_PASSWORD
keytool -list -keystore "$FDROID_KEYSTORE" -storepass:env FDROID_KEYSTORE_PASSWORD -alias "$FDROID_KEY_ALIAS" \
    >/dev/null 2>&1 || fail "The password or the alias in $FDROID_DIR/config.yml doesn't fit the keystore."

base64 -w0 "$LADYBIRD_KEYSTORE" | set_secret sign-draft LADYBIRD_KEYSTORE_BASE64
printf '%s' "$LADYBIRD_KEYSTORE_PASSWORD" | set_secret sign-draft LADYBIRD_KEYSTORE_PASSWORD
printf '%s' "$LADYBIRD_KEY_ALIAS" | set_secret sign-draft LADYBIRD_KEY_ALIAS
# As in build.gradle.kts, the key's password is the keystore's unless it has its own.
printf '%s' "${LADYBIRD_KEY_PASSWORD:-$LADYBIRD_KEYSTORE_PASSWORD}" | set_secret sign-draft LADYBIRD_KEY_PASSWORD

base64 -w0 "$FDROID_KEYSTORE" | set_secret fdroid FDROID_KEYSTORE_BASE64
printf '%s' "$FDROID_KEYSTORE_PASSWORD" | set_secret fdroid FDROID_KEYSTORE_PASSWORD
printf '%s' "$FDROID_KEY_PASSWORD" | set_secret fdroid FDROID_KEY_PASSWORD
printf '%s' "$FDROID_KEY_ALIAS" | set_secret fdroid FDROID_KEY_ALIAS

# Makes a deploy key that can push to one repository, and sets it as a secret. Only GitHub keeps the private key.
KEY_DIR=$(mktemp -d)
trap 'rm -rf "${KEY_DIR:?}"' EXIT
make_deploy_key() {
    local repo=$1 title=$2 environment=$3 name=$4 old id
    old=$(gh api "repos/$repo/keys" --jq ".[] | select(.title == \"$title\") | .id")
    ssh-keygen -q -t ed25519 -N "" -C "$title" -f "$KEY_DIR/$name"
    gh repo deploy-key add "$KEY_DIR/$name.pub" --title "$title" --allow-write --repo "$repo" >/dev/null
    set_secret "$environment" "$name" < "$KEY_DIR/$name"
    # The ones that earlier runs of this made. Nothing has their private keys any more.
    for id in $old; do
        gh api --method DELETE "repos/$repo/keys/$id"
    done
}
make_deploy_key "$GITHUB_REPO" "Release tags (release.yml)" publish-prerelease TAG_DEPLOY_KEY
make_deploy_key "$FDROID_REPO" "F-Droid updates (weekly-release.yml)" fdroid FDROID_DEPLOY_KEY

echo
echo "Done. Your local files are unchanged. GitHub has these secrets now:"
for environment in sign-draft publish-prerelease fdroid; do
    gh secret list --env "$environment" --repo "$GITHUB_REPO" --json name --jq ".[] | \"  $environment: \(.name)\""
done
