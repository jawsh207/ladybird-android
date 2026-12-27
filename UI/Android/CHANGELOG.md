# Changelog

All notable changes to Ladybird for Android, the unofficial Android port of the [Ladybird](https://ladybird.org)
browser. Versions follow `major.minor.patch`, with a fourth number for a fix between two of them, and stay below 1.0
while the port is in alpha. [Documentation/BuildInstructionsAndroid.md](../../Documentation/BuildInstructionsAndroid.md)
explains how releases are made.

## Unreleased

### Changed
- Small changes of a page are laid out on one thread, which is faster on phones than waking others for it.
