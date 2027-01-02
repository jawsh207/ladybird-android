# Adalia

Adalia is an unofficial version of [Vedalia](https://github.com/kleops9/ladybird-android), with changes that Vedalia may
not have yet. It has its own name, icon, colors and app ID (`app.adalia.browser`), so it installs next to Vedalia.

- The branch `android` of this repository is a copy of Vedalia's. Changes for Vedalia start from it.
- The branch `adalia` is Vedalia's `android` with those changes merged, and this directory.
- `brand.py` turns a checkout of it into Adalia. Builds run it, and nothing that it changes is committed.

The repository's page shows [.github/README.md](../../../.github/README.md), which GitHub prefers to Vedalia's in the root.
Its list of what Vedalia doesn't have yet has to stay true: when Vedalia merges one of the changes, it goes from the list.

Vedalia's and Ladybird's workflows have no `schedule` here. They skip themselves in this repository, but GitHub turns off
the workflows of forks that run some on a schedule. When a merge brings a schedule back or a new one, remove it. If GitHub
did turn them off, the button on the **Actions** tab turns them on again.

## Releases

[adalia.yml](../../../.github/workflows/adalia.yml) builds and tests each push to `adalia`. Once that passed, **Actions ›
Release Adalia** ([adalia-release.yml](../../../.github/workflows/adalia-release.yml)) signs its APK and publishes it on
GitHub. Nothing is released until someone starts that.

It needs an environment called `adalia-release` in the repository's settings, with
these secrets in it: `ADALIA_KEYSTORE_BASE64` (the keystore, as `base64 -w0` prints it), `ADALIA_KEYSTORE_PASSWORD` and
`ADALIA_KEY_ALIAS`. The key has the keystore's password. With a required reviewer in the environment,
each release waits for an approval.

Keep copies of the keystore and its password in two safe places. Without them, no later version installs over the ones
that people have. Never commit them, and don't paste them in a chat or an issue.

## Zapstore

Adalia is set up for [Zapstore](https://zapstore.dev), the Nostr app store, as jawsh207's other apps are.
[zapstore.yaml](../../../zapstore.yaml) is the listing. Releases get there by **Actions › Zapstore publish**, run after each
one is published on GitHub. It needs a signer app with the Nostr key, such as Amber:

1. In the signer, make a bunker connection and copy its `bunker://` link. The link that the other apps use works too.
2. Add it to the environment `adalia-release` as a secret called `SIGN_WITH`.
3. Run **Zapstore publish** from the branch `adalia` with the `npub`, and approve it in the environment. Keep the signer
   open: it asks for the connection, within three minutes, and then for each signature.

The first run also claims the app for that key, for about two years. **Dry run** checks the listing, the APK and the claim,
and sends nothing. **Zapstore claim** does the claim alone, for the button on zapstore.dev. Both use the release key, which
stays in the run.
