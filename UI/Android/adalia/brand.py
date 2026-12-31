#!/usr/bin/env python3
# Turns the sources of Vedalia into those of Adalia, in place: its name, app ID, icon, links and "About" text.
#
# Builds run it on a fresh checkout, and what it changes is never committed. So the branch only adds files to
# Vedalia's, and merging a new version of Vedalia doesn't conflict with its new name in every language.
#
# It stops with an error when something that it expects to replace is gone, rather than build an app that is half
# Vedalia.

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


def rename(text):
    text = text.replace(UPSTREAM_REPOSITORY, REPOSITORY).replace("org.unllock.ladybird", APP_ID)
    # The whole word's stem, as some languages inflect it.
    return text.replace("Vedali", "Adali").replace("vedali", "adali")


def main():
    if 'applicationId = "org.unllock.ladybird"' not in (ANDROID / "build.gradle.kts").read_text(encoding="utf-8"):
        sys.exit("build.gradle.kts doesn't have Vedalia's app ID. Was this run before?")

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

    # A debug build has the same icon. Its label tells it apart.
    (ANDROID / "src/debug/res/drawable/ic_launcher_background.xml").unlink(missing_ok=True)
    shutil.copytree(ANDROID / "adalia/res", RESOURCES, dirs_exist_ok=True)

    print(f"Adalia: {APP_ID}, {len(strings)} languages")


if __name__ == "__main__":
    main()
