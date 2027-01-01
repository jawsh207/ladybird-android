#!/usr/bin/env python3
# Turns the sources of Vedalia into those of Adalia, in place: its name, app ID, icon, colors, links and "About" text.
#
# Builds run it on a fresh checkout, and what it changes is never committed. So the branch only adds files to
# Vedalia's, and merging a new version of Vedalia doesn't conflict with its new name in every language.
#
# It stops with an error when something that it expects to replace is gone, rather than build an app that is half
# Vedalia.

import os
import pathlib
import re
import shutil
import sys

ANDROID = pathlib.Path(__file__).resolve().parent.parent
RESOURCES = ANDROID / "src/main/res"

APP_ID = "app.adalia.browser"
REPOSITORY = "jawsh207/ladybird-android"
UPSTREAM_REPOSITORY = "kleops9/ladybird-android"

# FIXME: Translate it. It's the same in every language for now.
ABOUT_TEXT = (
    "Adalia is a web browser for Android with the engine of Ladybird, which is new, based on web standards, and "
    "borrows no code from other browsers.\\n\\n"
    "It is an unofficial version of Vedalia, kleops9\\'s Android port of Ladybird, with changes that Vedalia may not "
    "have yet. Neither the Ladybird project nor Vedalia makes or supports it, so please report problems to Adalia.\\n\\n"
    "The name comes from Adalia bipunctata, the two-spot ladybird.\\n\\n"
    "Adalia is a hobby project, made in spare time with the help of Claude, Anthropic\\'s AI assistant. It is "
    "experimental, and not for anything sensitive.\\n\\n"
    f"ladybird.org · github.com/{UPSTREAM_REPOSITORY} · github.com/{REPOSITORY}"
)

# The colors of the brand: the red of a two-spot ladybird's wings around the page, which is darker in the dark theme,
# and for what can be pressed. Text passes WCAG's 4.5:1 on each. Vedalia's names for them stay, as layouts use them.
COLORS = {
    "values": {
        "brand_indigo": "#FFB12D0F",
        "brand_indigo_900": "#FF4A1306",
        "brand_violet_100": "#FFFFB59E",
        "brand_violet_10": "#FFFFD9CC",
        "accent": "#FFC0330F",
        "accent_tint": "#14C0330F",
        "ntp_hero_bottom": "#FF3A0D04",
        "ntp_hero_light": "#40FF8A5C",
        "ntp_card": "#FFFFF1EC",
        # Darker than the toolbar, and not lighter as Vedalia's: its white text would be hard to read on a lighter red.
        "chrome_omnibox": "#2E000000",
        "chrome_omnibox_focused": "#42000000",
        "tile_1": "#FFB12D0F",
        "tile_2": "#FF8F2A12",
        "tile_3": "#FFD0431C",
        "tile_4": "#FF7A3B1E",
        "tile_5": "#FFA8481F",
        "tile_6": "#FF5E2A1C",
        "incognito_toolbar": "#FF1F1F22",
        "incognito_omnibox": "#FF2D2D31",
        "incognito_border": "#FF424247",
        "incognito_text_secondary": "#FFD3D3D8",
    },
    "values-night": {
        "accent": "#FFFF9A7A",
        "accent_tint": "#24FF9A7A",
    },
}


# What is read on what in the light theme, by the names above. A color that lets another one through is on that one.
READ_ON = [
    ("#FFFFFFFF", "brand_indigo", None),
    ("brand_violet_10", "brand_indigo", None),
    ("#FFFFFFFF", "chrome_omnibox", "brand_indigo"),
    ("brand_violet_10", "chrome_omnibox", "brand_indigo"),
    ("#FFFFFFFF", "chrome_omnibox_focused", "brand_indigo"),
    ("brand_violet_10", "chrome_omnibox_focused", "brand_indigo"),
    ("#FFFFFFFF", "accent", None),
    *(("#FFFFFFFF", f"tile_{number}", None) for number in range(1, 7)),
]


def channels(color):
    value = COLORS["values"].get(color, color).removeprefix("#")
    return [int(value[index : index + 2], 16) / 255 for index in range(0, 8, 2)]


def contrast(text, background, behind):
    """The contrast that WCAG defines, from 1 to 21."""

    def luminance(rgb):
        linear = [value / 12.92 if value <= 0.04045 else ((value + 0.055) / 1.055) ** 2.4 for value in rgb]
        return 0.2126 * linear[0] + 0.7152 * linear[1] + 0.0722 * linear[2]

    alpha, *rgb = channels(background)
    if behind:
        rgb = [value * alpha + other * (1 - alpha) for value, other in zip(rgb, channels(behind)[1:])]
    darker, lighter = sorted((luminance(channels(text)[1:]), luminance(rgb)))
    return (lighter + 0.05) / (darker + 0.05)


def check_contrast():
    for text, background, behind in READ_ON:
        if (ratio := contrast(text, background, behind)) < 4.5:
            sys.exit(f"{text} has a contrast of only {ratio:.2f} on {background}")


def edit(path, change):
    text = path.read_text(encoding="utf-8")
    new_text = change(text)
    if new_text != text:
        path.write_text(new_text, encoding="utf-8")


def replace_once(path, old, new):
    text = path.read_text(encoding="utf-8")
    if text.count(old) != 1:
        sys.exit(f"{path}: expected '{old}' once, but it's there {text.count(old)} times")
    path.write_text(text.replace(old, new), encoding="utf-8")


def replace_string(path, name, value):
    text = path.read_text(encoding="utf-8")
    pattern = re.compile(rf'(<string name="{name}"[^>]*>).*?(</string>)', re.DOTALL)
    if len(pattern.findall(text)) != 1:
        sys.exit(f"{path}: expected the string {name} once")
    path.write_text(pattern.sub(lambda match: match[1] + value + match[2], text), encoding="utf-8")


def replace_color(path, name, value):
    text = path.read_text(encoding="utf-8")
    new_text, count = re.subn(rf'(<color name="{name}">)[^<]*(</color>)', rf"\g<1>{value}\g<2>", text)
    if count != 1:
        sys.exit(f"{path}: expected the color {name} once, but it's there {count} times")
    path.write_text(new_text, encoding="utf-8")


def rename(text):
    text = text.replace(UPSTREAM_REPOSITORY, REPOSITORY).replace("org.unllock.ladybird", APP_ID)
    # The whole word's stem, as some languages inflect it.
    return text.replace("Vedali", "Adali").replace("vedali", "adali")


def main():
    check_contrast()
    if 'applicationId = "org.unllock.ladybird"' not in (ANDROID / "build.gradle.kts").read_text(encoding="utf-8"):
        sys.exit("build.gradle.kts doesn't have Vedalia's app ID. Was this run before?")

    # A build without a version of its own has Vedalia's.
    if version_name := os.environ.get("ADALIA_VERSION_NAME"):
        version_code = int(os.environ["ADALIA_VERSION_CODE"])
        replace_once(ANDROID / "build.gradle.kts", "versionCode = appVersionCode", f"versionCode = {version_code}")
        replace_once(ANDROID / "build.gradle.kts", "versionName = appVersion\n", f'versionName = "{version_name}"\n')

    # The links in the "About" text are found by these addresses. Ours is added to them.
    replace_once(
        ANDROID / "src/main/java/org/serenityos/ladybird/LadybirdActivity.kt",
        f'listOf("ladybird.org", "github.com/{UPSTREAM_REPOSITORY}")',
        f'listOf("ladybird.org", "github.com/{UPSTREAM_REPOSITORY.replace("kleops9", "@UPSTREAM@")}", "github.com/{REPOSITORY}")',
    )

    files = [path for path in (ANDROID / "src").rglob("*") if path.suffix in (".kt", ".xml", ".cpp", ".h")]
    for path in [*files, ANDROID / "build.gradle.kts", ANDROID / "run-emulator-tests.sh"]:
        edit(path, rename)
    edit(
        ANDROID / "src/main/java/org/serenityos/ladybird/LadybirdActivity.kt",
        lambda text: text.replace("@UPSTREAM@", "kleops9"),
    )

    strings = sorted(RESOURCES.glob("values*/strings.xml"))
    for path in strings:
        if '"about_text"' in path.read_text(encoding="utf-8"):
            replace_string(path, "about_text", ABOUT_TEXT)
    # French drops the e before a vowel.
    edit(
        RESOURCES / "values-fr/strings.xml",
        lambda text: re.sub(r"\b([Dd]|[Qq]u)e Adalia", r"\1\\'Adalia", text),
    )
    replace_string(RESOURCES / "values/strings.xml", "app_label", "Adalia")
    replace_string(RESOURCES / "values/strings.xml", "app_name_subtitle", "based on Ladybird")

    for directory, colors in COLORS.items():
        for name, value in colors.items():
            replace_color(RESOURCES / directory / "colors.xml", name, value)
    replace_once(RESOURCES / "drawable/bg_frame_rate.xml", "#B3190C4A", "#B34A1306")

    # A debug build has the same icon. Its label tells it apart.
    (ANDROID / "src/debug/res/drawable/ic_launcher_background.xml").unlink(missing_ok=True)
    shutil.copytree(ANDROID / "adalia/res", RESOURCES, dirs_exist_ok=True)

    print(f"Adalia: {APP_ID}, {len(strings)} languages")


if __name__ == "__main__":
    main()
