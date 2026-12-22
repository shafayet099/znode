# Contributing to znode

Thanks for helping make znode better.

## Before you start
- znode is an unofficial Android shell around the public muse.ai web app.
  It has no server and no znode account.
- Keep the core rules: all features free, no auto-approve of permission
  cards, no auto-rotation across accounts to dodge usage limits, and team
  messages only into a dedicated verified team session (never a 1-1 chat).
- Never commit a keystore, password, token, cookie, diagnostics log with
  personal data, or screenshots showing private chats.

## Build and test
See the build section in [README.md](README.md) and
[GRADLE-BUILD.md](GRADLE-BUILD.md). The app is pure Java: Gradle
(wrapper 8.7, AGP 8.5.2) is the primary build and the scripted
`aapt2 -> javac -> d8 -> zipalign -> apksigner` pipeline
(`app/build.sh`) is the fallback; both build the same files. Run
`./gradlew :app:fixtureTest` (160 JVM fixtures) and
`./gradlew :app:lintRelease` before sending changes. Signing
passwords come from the environment only — never commit a keystore,
`local.properties`, or a password.

Install updates over the old app. Never uninstall first when testing login
persistence, because slot data is removed with the app.

## Reporting bugs
Open an issue with:
- znode version and Android version / phone model
- exact steps and what you expected
- screenshot or screen recording if it is a UI problem
- the relevant lines from About > Diagnostics (check them first; they should
  contain no chat content, URLs, or tokens)

## Pull requests
Keep changes focused. Explain what changed, why, and how you tested it on a
real phone. DOM selectors for muse.ai are fragile, so say which page state
you tested (logged in/out, chat open, team session, downloads, usage).
