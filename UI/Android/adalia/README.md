# Adalia

Adalia is an unofficial version of [Vedalia](https://github.com/kleops9/ladybird-android), with changes that Vedalia may
not have yet. It has its own name, icon, colors and app ID (`app.adalia.browser`), so it installs next to Vedalia.

- The branch `android` of this repository is a copy of Vedalia's. Changes for Vedalia start from it.
- The branch `adalia` is Vedalia's `android` with those changes merged, and this directory.
- `brand.py` turns a checkout of it into Adalia. Builds run it, and nothing that it changes is committed.

The repository's page shows [.github/README.md](../../../.github/README.md), which GitHub prefers to Vedalia's in the root.
Its list of what Vedalia doesn't have yet has to stay true: when Vedalia merges one of the changes, it goes from the list.

## Releases

[adalia.yml](../../../.github/workflows/adalia.yml) builds and tests each push to `adalia`. When that passed,
[adalia-sign.yml](../../../.github/workflows/adalia-sign.yml) signs the APK, once its owner approves it, and attaches it to a
draft that isn't public. Publishing the draft on GitHub is the release.

It needs an environment called `adalia-release` in the repository's settings, with its owner as a required reviewer, and
these secrets in it: `ADALIA_KEYSTORE_BASE64` (the keystore, as `base64 -w0` prints it), `ADALIA_KEYSTORE_PASSWORD` and
`ADALIA_KEY_ALIAS`. The key has the keystore's password.

Keep copies of the keystore and its password in two safe places. Without them, no later version installs over the ones
that people have. Never commit them, and don't paste them in a chat or an issue.
