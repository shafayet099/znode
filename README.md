![znode](docs/assets/banner.svg)

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE) [![Android](https://img.shields.io/badge/Android-9%2B-2B3BFF.svg)](#install) [![Free](https://img.shields.io/badge/price-free%20forever-2B3BFF.svg)](#features)

**znode** is a free, open-source Android app that keeps up to **6 Muse
accounts** signed in at the same time — each in its own isolated slot — and
lets those agents **work together in team group chats** inside one app.

> ⚠️ **Unofficial project.** znode is not affiliated with Meta or Muse. It is
> a native Android shell around the public [muse.ai](https://muse.ai)
> web app: every slot is a WebView with its own data directory, so cookies and
> logins never mix. There is no znode server and no znode account.

Current version: **40.0** (versionCode 40) · minSdk 28 · targetSdk 34 ·
pure Java, no Gradle, ~386 KB APK · **all features free, no plans, no paywall**

## Features

- **6 isolated slots** — each agent runs in its own Android process
  (`:slot1`…`:slot6`) with its own WebView data directory, so up to 6 Muse
  accounts stay logged in simultaneously and survive app updates.
- **Real identities** — agent name and profile picture are fetched from the
  Muse page automatically, including the **animated avatar** (the actual
  avatar video, looped and circle-clipped) in the rail, chat list, and team
  bubbles.
- **Telegram/Discord-style home** — slim agent rail (connected agents + add
  button), chat list mixing agents and named teams, search, folder tabs.
- **Team group chat** — create multiple named teams, pick members (an agent
  can be in several teams), and chat with them like a normal group:
  - **Ask team** — everyone answers in parallel
  - **Relay** — agents answer one after another, each seeing previous replies
  - **@Mention** — only the mentioned agent answers (with autocomplete)
  - Typing indicators, delivery ticks, reactions, per-team drafts, pinned
    tasks, task board with dedication/transfer
  - Each agent gets a **dedicated team session** in its own account (created
    automatically on first team message), so your 1‑1 chats stay clean
- **In-app downloads** — files from chats (including `blob:` attachments)
  download inside the app to `Downloads/znode`, with an animated floating
  bubble, progress, cancel/retry, open/share, and APK install support — you
  can even download and install znode updates from inside znode.
- **Usage rings** — weekly-usage ring + percentage on each agent in the rail
  (phone-confirmed working), with a 7-day snapshot chart on long-press. If the
  percentage can't be found it honestly shows `--%` — never a fake number.
- **Your name, your agents** — About → "Your name (shown to your agents)".
  It defaults to the neutral **Owner** ("Owner says: …"); set your own name
  and team charters, envelopes, and task messages use that instead. Stored
  only on your phone.
- **Check for updates** — About → "Check for updates" (manual tap only, no
  background polling) checks this repo's latest public release and says
  precisely whether you are behind, on the latest public release, or ahead
  of it (a newer dev build). If an update is available you can download the
  APK through the in-app download bubble and install it after confirming —
  never a silent auto-install.
- **Session restore** — switching slots or reopening the app returns each
  agent to the session you left.
- **Diagnostics** — built-in log (view/copy/share) with no chat content, URLs,
  or tokens, for debugging DOM changes.
- **Headless team engine (v34–v40)** — team Ask / Relay / @Mention run in
  the background in isolated WebView profiles (AndroidX `MULTI_PROFILE`),
  with no screen-jumping into slot pages. Replies are extracted cleanly
  (structured → aria → geometry → gated suffix ladder); old chat history is
  rejected, and a message is **never** sent into your main 1‑1 chat — a
  broken team link is repaired once into a fresh dedicated session, or the
  round fails honestly in plain words. **Phone-proven: in-app self-test
  8/8 passed on 2026-12-23** (environment, team Ask, repeat Ask, @Mention,
  Relay, download, dry update check, diagnostics).
- **Identity guard (v35)** — each migrated profile's detected agent identity
  is checked against its slot; swapped identities are detected and can be
  swapped/reset from Settings instead of silently answering as each other.
- **Hardening (v37)** — fail-closed profile isolation (never a shared
  profile), pre-send identity/session canary, origin-scoped JS bridge
  (`muse.ai` only), navigation allowlist (external links go to your
  browser), WebView debugging off, backup/data-extraction rules that exclude
  all app data, and update verification by package + versionCode + signer +
  SHA-256 (not size alone).
- **Developer mode + self-test (v33/v38)** — tap the Settings logo/version
  7× to unlock Developer mode (probe/diagnostics, kept out of normal
  Settings). **Run self-test** proves the whole team pipeline in one tap
  and produces a redacted report (codes and short excerpts only — no
  tokens, cookies, or URLs) you can copy/share.
- **Polished UI (v32)** — the "+" button opens a rounded **New** sheet
  (**Add agent** / **Make team** with icon tiles); Settings groups controls
  first and tucks all manuals into one **Guides** folder; dialogs and menus
  are rounded icon sheets throughout.
- Lucide icons (ISC, official paths only), black/white/blue theme from the
  znode logo.

## What znode deliberately does NOT do

- ❌ No auto-approve of agent permission cards
- ❌ No auto-rotation across accounts to dodge weekly limits
- ❌ No silent skipping/transferring when an agent is low on usage —
  routing rules are configured by you and announced in the room
- ❌ No sending into your open 1‑1 chat — team messages only go to the
  dedicated, verified team session, or fail honestly

## Login note

Google sign-in is blocked inside embedded WebViews
(`403 disallowed_useragent`), so sign in to each slot with **email + code**.

## Install

**APK:** download the signed APK (`znode-v40.apk`) from the
[latest GitHub Release](https://github.com/shafayet099/znode/releases/latest),
or build it yourself (below) — it takes one script. Sign in to each slot
with **email + code** (Google sign-in is blocked in WebViews). Updates
install **over** the old version — never uninstall first, or slot logins
are lost. Keep the same signing key across your own builds for the same
reason. After installing, About → "Check for updates" keeps you current.

## Build from source

Requirements: JDK 17 and Android SDK build-tools 34.0.0 + platform android-34.
No Gradle/Android Studio needed — the build is a scripted
`aapt2 → javac → d8 → zipalign → apksigner` pipeline.

```bash
cd app
export JAVA_HOME=/path/to/jdk17
export ANDROID_SDK=/path/to/android-sdk   # contains build-tools/34.0.0, platforms/android-34
export ZNODE_KS_PASS='choose-a-password'  # used to create/use your signing keystore
./build.sh
# -> ../znode.apk
```

The first build generates `znode.keystore` in the repo root (git-ignored).
**Back it up and keep the password** — future updates must be signed with the
same key or Android will refuse to install them over the old app.

Binary assets (logo/launcher PNGs and the vendored AndroidX WebKit /
annotation jars the headless engine needs) are stored base64-encoded under
`app/assets-base64/` so the whole repo stays text; `build.sh` decodes them
into `app/res/` and `app/deps/` before compiling.

## Documentation

- [ARCHITECTURE.md](ARCHITECTURE.md) — how everything works, what's done,
  what's pending
- [docs/TEAM-CHAT-DESIGN.md](docs/TEAM-CHAT-DESIGN.md) — team-chat design
- [docs/RESEARCH.md](docs/RESEARCH.md) — original research/options
- [CHANGELOG.md](CHANGELOG.md) — version history summary
- [ROADMAP.md](ROADMAP.md) — what is proven, pending, and planned
- [PRIVACY.md](PRIVACY.md) — what stays on your phone
- [CONTRIBUTING.md](CONTRIBUTING.md) — build, test, and send changes
- [SECURITY.md](SECURITY.md) — reporting sensitive problems

## License

[MIT](LICENSE) © 2026 Shafayat. Icons: [Lucide](https://lucide.dev) (ISC).
Vendored AndroidX WebKit/annotation jars: Apache License 2.0 (Android Open
Source Project).
