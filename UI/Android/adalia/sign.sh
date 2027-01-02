#!/bin/bash
#
# Signs an APK of Adalia with the key in KEYSTORE_BASE64:
#
#   UI/Android/adalia/sign.sh <unsigned APK> <signed APK>
#
# Fails if the APK isn't the version in VERSION and VERSION_CODE, or if it holds other libraries than arm64-v8a's.

set -euo pipefail

UNSIGNED=$1
SIGNED=$2
TOOLS=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)

# Copying from a phone can add spaces, line breaks and invisible marks to a pasted secret. The Zapstore workflows drop them
# in the same way.
KEYSTORE_BASE64=$(printf '%s' "${KEYSTORE_BASE64:-}" | LC_ALL=C tr -cd 'A-Za-z0-9+/=')
KEYSTORE_PASSWORD=$(printf '%s' "${KEYSTORE_PASSWORD:-}" | LC_ALL=C tr -cd '\041-\176')
KEY_ALIAS=$(printf '%s' "${KEY_ALIAS:-}" | LC_ALL=C tr -cd '\041-\176')

if [ -z "${KEYSTORE_BASE64:-}" ] || [ -z "${KEYSTORE_PASSWORD:-}" ] || [ -z "${KEY_ALIAS:-}" ]; then
    echo "::error::The environment adalia-release has no signing key. See UI/Android/adalia/README.md."
    exit 1
fi

ACTUAL=$("$TOOLS/aapt2" dump badging "$UNSIGNED" | sed -n 1p)
EXPECTED="package: name='app.adalia.browser' versionCode='$VERSION_CODE' versionName='$VERSION'"
if [[ "$ACTUAL" != "$EXPECTED"* ]]; then
    echo "::error::The APK should be $EXPECTED, but it is $ACTUAL"
    exit 1
fi
ABIS=$(unzip -Z1 "$UNSIGNED" 'lib/*' | cut -d/ -f2 | sort -u)
if [ "$ABIS" != arm64-v8a ]; then
    echo "::error::The APK should hold the libraries of arm64-v8a and no others, but it has: $ABIS"
    exit 1
fi

umask 077
KEYSTORE=$(mktemp)
trap 'rm -f "$KEYSTORE" "$SIGNED.aligned" "$SIGNED.idsig"' EXIT
printf '%s' "$KEYSTORE_BASE64" | base64 --decode > "$KEYSTORE"
unset KEYSTORE_BASE64
"$TOOLS/zipalign" -f -P 16 4 "$UNSIGNED" "$SIGNED.aligned"
export KEYSTORE_PASSWORD
"$TOOLS/apksigner" sign --ks "$KEYSTORE" --ks-pass env:KEYSTORE_PASSWORD --key-pass env:KEYSTORE_PASSWORD \
    --ks-key-alias "$KEY_ALIAS" --out "$SIGNED" "$SIGNED.aligned"
"$TOOLS/apksigner" verify "$SIGNED"
chmod 644 "$SIGNED"
