<p align="center">
  <img src="../UI/Android/adalia/images/icon.svg" width="140" alt="Adalia's icon: a red-orange circle with two black dots and a line between them">
</p>

<h1 align="center">Adalia</h1>

<p align="center">An experimental web browser for Android, based on <a href="https://github.com/kleops9/ladybird-android">Vedalia</a> and <a href="https://ladybird.org">Ladybird</a>.</p>

<p align="center">
  <img src="../UI/Android/adalia/images/new-tab-light.png" width="260" alt="The new tab page of Adalia in the light theme, with a red band, its icon and a search field">
  <img src="../UI/Android/adalia/images/new-tab-dark.png" width="260" alt="The same page in the dark theme, with a darker red band">
</p>

> [!WARNING]
> **Adalia is alpha software and an experiment.** Expect crashes, sites that don't work, and lost tabs or settings.
> Don't use it for banking, passwords, private accounts or anything else that matters. Keep another browser for those.

> [!IMPORTANT]
> Adalia is unofficial. Neither the Ladybird project nor Vedalia makes or supports it. Please report problems with it
> [here](https://github.com/jawsh207/ladybird-android/issues), not to them.

## Why "Adalia"?

*Adalia bipunctata* is the two-spot ladybird: a small red beetle with one black dot on each wing. That's the icon, too.

The name follows a line of ladybirds. [Ladybird](https://ladybird.org) is the browser and its engine.
[Vedalia](https://github.com/kleops9/ladybird-android), named after a ladybird that saved California's citrus crop in the
1880s, brought it to Android. Adalia is a relative of both: the same family, with spots of its own.

## What it is

[kleops9](https://github.com/kleops9) ported Ladybird to Android as Vedalia, and nearly everything here is the work of
that project and of Ladybird's developers. Adalia is Vedalia with a few changes that are tried here first. They're offered
to Vedalia as well, so once it has them, they aren't a difference any more.

What Adalia has that Vedalia doesn't yet:

- **Faster pages:** on phones with a few cores much faster than the others, the page on screen stays on those.
- **Smoother animations:** a picture that takes a little too long is drawn right away, rather than one refresh later.
- **Playable games:** buttons on the screen stay pressed while you hold them, and you can press several at once.
- **Desktop site for one tab:** turning it on changes that tab, and not all the others.
- **Better downloads:** "Download link" works on sites where you're logged in, and downloads show their progress in a
  notification and go on while you use other apps.
- **Its own look:** another name, icon and colors, so that you can have both apps and tell them apart.

On one phone, a Pixel 10 Pro XL at 60 Hz with JavaScript's JIT compiler off:

| | Vedalia, end of December 2026 | Adalia test build |
|---|---|---|
| Speedometer 3.1, two runs | 6.85, 6.88 | 7.71, 8.02 |

That's one phone and a few runs, so yours may differ. Chrome and the browsers based on it are still much faster.

## Trying it

Get the APK from [Releases](https://github.com/jawsh207/ladybird-android/releases/latest), or add
`https://github.com/jawsh207/ladybird-android` to [Obtainium](https://github.com/ImranR98/Obtainium), which tells you about
new versions. It needs a 64-bit ARM phone with Android 11 or later.

If you want the more tested app, use [Vedalia](https://github.com/kleops9/ladybird-android). It's alpha software as well.

## Security

A browser opens pages that nobody has checked, so please take the warning above seriously.

- Security fixes come from Ladybird through Vedalia. They're merged here daily, but only reach your phone with a release,
  which someone has to approve. That can take longer than with Vedalia.
- Every build has to pass Vedalia's tests on emulators with Android 11 and 15 before it can be released.
- Nobody has audited Adalia. Much of its own code is written with Claude, Anthropic's AI assistant.
- To report a vulnerability, please [do it privately](https://github.com/jawsh207/ladybird-android/security/advisories/new)
  and not as a public issue. One that Vedalia has too should also go
  [to Vedalia](https://github.com/kleops9/ladybird-android/security).

## How it's made

Adalia is a hobby project by [jawsh207](https://github.com/jawsh207), made in spare time with
[Claude](https://claude.com). There's no guarantee of support, updates, or that it goes on.

- `adalia`: this app. [UI/Android/adalia](../UI/Android/adalia) has what turns Vedalia into it, and how releases are made.
- `android`: a copy of Vedalia's branch, which changes for Vedalia start from.

[Vedalia's README](../README.md) and
[its build instructions](../Documentation/BuildInstructionsAndroid.md) explain how the app works and how to build it.

Adalia, Vedalia and Ladybird are under the 2-clause BSD license, in [LICENSE](../LICENSE).
