# Vedalia (Ladybird)

An unofficial Android port of [Ladybird](https://ladybird.org), the truly independent web browser that uses a novel
engine based on web standards.

*Vedalia: the ladybird brought to California in the 1880s to save the citrus crop from pests.*

<p align="center">
  <img src="UI/Android/images/demo.gif" width="190" alt="Vedalia opening ladybird.org from the new tab page, scrolling it, opening a Wikipedia article in a new tab, and showing its tabs">
  <img src="UI/Android/fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="190" alt="The new tab page of Vedalia, with its indigo band, a search field and the most visited sites">
  <img src="UI/Android/fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="190" alt="A Wikipedia article in Vedalia, in dark mode">
  <img src="UI/Android/fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" width="190" alt="The tab switcher of Vedalia, with six tabs">
</p>

> [!IMPORTANT]
> This port is made outside the Ladybird project, which doesn't support it. Please report problems with it
> [here](https://github.com/kleops9/ladybird-android/issues), not to the Ladybird project. Like Ladybird itself, it's
> alpha software: expect sites that don't work, and crashes.

## About this project

Vedalia is made in spare time by [kleops9](https://github.com/kleops9) together with
[Claude Code](https://claude.com/claude-code), Anthropic's AI coding assistant. There's no guarantee of support, though
reports and suggestions are welcome.

## Trying it

Download the APK of the [latest release](https://github.com/kleops9/ladybird-android/releases) on your phone, and open
it to install it. Android asks once to allow installing apps from your browser or file manager. It needs a 64-bit ARM
phone with Android 11 or later. New releases install over the old one.

To get updates on your phone, use one of these. Both install the same APKs, signed with the same key:
- **F-Droid:** on your phone, [open the repository in F-Droid](https://fdroid.link/#https://kleops9.github.io/ladybird-android-fdroid/repo?fingerprint=E51AAFCA96A6CCCB85EAE737E1307A01A5ACBDB58A1999BE242C25B7C2042D0F),
  or scan this code with the F-Droid app, under Settings › Repositories:

  <img src="UI/Android/images/fdroid-repo-qr.png" width="160" alt="QR code of the F-Droid repository's address and fingerprint">

  You can also add `https://kleops9.github.io/ladybird-android-fdroid/repo` there by hand. Its fingerprint is
  `E51AAFCA96A6CCCB85EAE737E1307A01A5ACBDB58A1999BE242C25B7C2042D0F`. This is the project's own repository: the app
  isn't in F-Droid's main one.
- **[Obtainium](https://obtainium.imranr.dev):** add `https://github.com/kleops9/ladybird-android`. Turn on
  "Include prereleases" to test versions before they're released, which F-Droid doesn't offer.

The [changelog](UI/Android/CHANGELOG.md) lists what each release brings and what doesn't work yet.

## Known problems

- Large downloads that keep pausing over a VPN (such as ProtonVPN Secure Core): set Settings › Advanced ›
  Connections per download to 2, or 1.

## How it compares

These numbers are a reference point to measure later releases against, not a verdict. They come from a Samsung Galaxy
A15 (SM-A156B, 90 Hz screen):
- A test build of Vedalia 0.4.5.1, with upstream Ladybird as of 2026-12-28, measured on 2026-12-28.
- Chrome 158 and Firefox 161, measured on 2026-12-08.
- No ad blocking, and Cloudflare's 1.1.1.1 for DNS in every browser.
- Every browser started with no tabs open and ran three times. The numbers are the averages.

Browsing the same five pages for about three minutes each time (Wikipedia, BBC News, GitHub, The Verge, CNN):

| | Vedalia | Chrome | Firefox |
|---|---|---|---|
| Memory (PSS of all its processes) | 1399 MB | 1219 MB | 1223 MB |
| CPU time | 244 s | 271 s | 279 s |
| Battery, as Android estimates it | 14.9 mAh | 14.1 mAh | 14.0 mAh |

Frames per second on a test page, out of the screen's 90:

| | Vedalia | Chrome | Firefox |
|---|---|---|---|
| 600 elements moved by JavaScript | 20 | 88 | 24 |
| 1500 circles drawn on a canvas | 11.5 | 80 | 40 |
| Scrolling a long article | 90 | 90 | 90 |

Vedalia uses the least CPU time here, and scrolls at the screen's rate. It uses about 15% more memory than Chrome and
Firefox, spread over 28 processes. Its battery use is about the same as theirs, but its three runs differed a lot, from
12.9 to 17.3 mAh. Animation is still slow. A test build with [#73](https://github.com/kleops9/ladybird-android/pull/73)
draws the circles at 22 frames per second.

## What's here

- `android`: the port, on top of the upstream engine. Releases are tagged `v0.x.y`.
- `master`: a mirror of [upstream Ladybird](https://github.com/LadybirdBrowser/ladybird).

The Android app is in [UI/Android](UI/Android), and the few changes to the engine are commits of their own on `android`.
[Documentation/BuildInstructionsAndroid.md](Documentation/BuildInstructionsAndroid.md) explains how to build it, how it
works, and how releases are made. Ladybird and this port are under the 2-clause BSD license, in [LICENSE](LICENSE).

## Security

Like Ladybird itself, Vedalia is alpha software, and isn't ready to be relied on for anything sensitive.

- **Reporting a vulnerability:** please [report it privately](https://github.com/kleops9/ladybird-android/security/advisories/new),
  and not as a public issue. [SECURITY.md](SECURITY.md) says what to include.
- **Who reviews the code:** much of the port is written with Claude Code. [kleops9](https://github.com/kleops9) approves
  what others contribute and every release. Every change has to pass the app's tests on emulators before it's merged.
- **Upstream's security fixes** come with the merges of upstream Ladybird, which are prepared up to three times a week.
  They reach a prerelease first, and the release usually about once a week, so a fix can take more than a week to get to
  the release.
- **Sandboxing:** as on other systems, documents from different sites run in separate renderer processes. On Android,
  each runs in an isolated process of its own, as image decoding does: Android gives it a user ID of its own, with no
  permissions and no access to the app's data, and a system-call filter confines it further. The GPU, network, media,
  audio, camera and WebRTC processes run as the app's own user, inside system-call filters of their own. The app itself
  and the Hub, which holds the cookies, have only the sandbox that Android gives every app. Settings › Advanced › Sandbox
  turns the engine's sandbox off, which is only meant for finding out whether it keeps a page from working.
  [More about the sandbox on Android](Documentation/ProcessArchitecture.md#sandboxing-on-android)

---

*The rest of this file is upstream Ladybird's README.*

# Ladybird

[Ladybird](https://ladybird.org) is a truly independent web browser, using a novel engine based on web standards.

> [!IMPORTANT]
> Ladybird is alpha software, so some websites won’t work, and it will crash sometimes.
> When that happens, tell us! You can report a broken site from inside the browser.
> After a crash, you can read the crash report and decide whether to send it.
> Our [privacy policy](https://ladybird.org/privacy/) has the details.

## Features

We aim to build a complete, usable browser for the modern web.

Ladybird uses a [multi-process architecture](Documentation/ProcessArchitecture.md) with a main UI process,
WebContent renderer processes, and helper processes for tasks such as networking, image decoding, compositing and media.

Documents from different sites run in separate renderer processes, each sandboxed from the rest of the system.
Image decoding and network connections are done out of process, separately for each site, to be more robust against
malicious content.

At the moment, many core library support components are inherited from SerenityOS:

- LibWeb: Web rendering engine
- LibJS: JavaScript engine
- LibWasm: WebAssembly implementation
- LibCrypto/LibTLS: Cryptography primitives and Transport Layer Security
- LibHTTP: HTTP/1.1 client
- LibGfx: 2D Graphics Library, Image Decoding and Rendering
- LibUnicode: Unicode and locale support
- LibMedia: Audio and video playback
- LibCore: Event loop, OS abstraction layer
- LibIPC: Inter-process communication

## How do I run this?

Download the alpha release for Linux or macOS from [ladybird.org](https://ladybird.org/download/).

To build it yourself, see the [build instructions](Documentation/BuildInstructionsLadybird.md).

Ladybird runs on Linux, macOS, Windows (with WSL2), and many other \*Nixes.

## How do I read the documentation?

Code-related documentation can be found in the [documentation](Documentation/) folder.

## Get in touch and participate!

Join [our Discord server](https://discord.gg/nvfjVJ4Svh) to participate in issue and development discussions.

Please read [Getting involved with Ladybird](Documentation/GettingStartedContributing.md) if you're new to Ladybird and want to help.

Before opening an issue, please see the [issue policy](CONTRIBUTING.md#issue-policy) and the [detailed issue-reporting guidelines](ISSUES.md).

The project participation guidelines can be found in [`CONTRIBUTING.md`](CONTRIBUTING.md).

## License

Ladybird is licensed under a 2-clause BSD license.
