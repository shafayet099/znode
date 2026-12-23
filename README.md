![znode](docs/assets/banner.svg)

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE) [![Android](https://img.shields.io/badge/Android-9%2B-2B3BFF.svg)](#install) [![Free](https://img.shields.io/badge/price-free%20forever-2B3BFF.svg)](#features)

**znode** is a free, open-source Android app that keeps up to **6 Muse
accounts** signed in at the same time — each in its own isolated slot — and
lets those agents **work together in team group chats** inside one app.

> ⚠️ **Unofficial project.** znode is not affiliated with Meta or Muse. It is
> a native Android shell around the public [muse.ai](https://muse.ai)
> web app: every slot is a WebView with its own data directory, so cookies and
> logins never mix. There is no znode server and no znode account.

Current version: **58.0** (versionCode 58) · minSdk 28 · targetSdk 34 ·
pure Java, Gradle build (manual script fallback), ~537 KB APK ·
**all features free, no plans, no paywall**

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
  8/8 at v40 and 16/16 at v44, both on 2026-12-23** (environment, team
  Ask, repeat Ask, @Mention, Relay, download, dry update check,
  diagnostics, plus the v42–v44 checks below).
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
- **Data layer (v42)** — a local SQLite mirror of the JSON stores (JSON
  stays the source of truth; a database failure never blocks the app)
  powers **global search** (agents/teams/messages/tasks/files) and a
  **Monitor** (counts, opens/team rounds over 7 days, usage history).
  **Export/import backup** covers teams, tasks, timelines, and plain
  settings only — never logins, cookies, session links, or tokens;
  import merges and never overwrites existing teams.
- **Team power (v43)** — team roles/divisions with an optional manager
  (carried in the charter, with role-suggestion chips), **Broadcast**
  mode with per-agent results, shared team files (manual forward by
  default; auto-forward is an announced opt-in), a task lifecycle
  (queued → working → blocked → verify → done, with verify-by and
  transfer notes), an optional manager summary after Ask/Broadcast,
  and scheduled team tasks that run while znode is open (stated plainly
  in the UI — nothing runs while the phone/app is closed).
- **Polish, security, reach (v44)** — optional **app lock** (PIN stored
  only as a salted hash, biometric unlock with PIN fallback, lock
  timing), dynamic launcher shortcuts per agent/team, grouped team
  notifications with quiet hours, login-health & storage screen (clear
  caches only — logins kept), dark/light/system themes, Bangla/English
  core labels, font-size options, and a first-run welcome guide that
  existing users updating are never nagged with.
- **Release hardening (v45)** — no new feature surface: the v44
  decisions for fresh install vs update, logged-out, offline, low RAM,
  delete-team-mid-round, process death (orphaned rounds are reported,
  never resent), migration honesty, rollback limits, and hidden
  developer diagnostics were extracted into pure helpers and locked by
  **160 JVM fixtures**; a Guides row states the rollback limits
  plainly (Android will not downgrade in place — export a backup,
  uninstall, install the old APK, import, sign in again). See
  [RELEASE-v45.md](RELEASE-v45.md).
- **v46-v58 (2026-12-23)** — English only (language setting and
  Bangla UI strings removed; agent names in any language still
  work) and Dark / Nord / Sakuga Ocean Soda / System themes with
  fixture-tested >=4.5:1 text contrast. Migrated agents now open
  in one profile-first agent surface (one Recents card) with
  warm in-place switching and preloading, a navigation stack
  that returns you where you came from, and keep-warm recovery.
  Downloads got a reliability sweep: every tap shows feedback
  immediately (toast + bubble), profile-cookie https/blob
  downloads, tap capture for file cards, and plain failure
  dialogs instead of silence. Weekly-usage refresh always ends
  with a result (success toast or failure dialog, never
  silence), and v55-v57 added **silent usage capture** — a
  hidden profile page reads the Weekly limit without opening
  the agent or touching your screen — plus a Muse web
  interaction engine that posts generic question / approval /
  reply-finished notifications (never auto-approves or answers).
  v58 fixes the rail usage badge wrapping over/cropping the
  profile picture in all themes. In-app self-test grew from 16
  to 39 steps; JVM fixtures from 160 to 234. **Honest caveat:
  v58 itself is not phone-proven yet, and silent usage capture
  is still being proven on a real phone** (manual capture
  works; silent capture succeeded once in v56-v57 testing and
  failed other times, with a manual fallback offered). See
  [RELEASE-v58.md](RELEASE-v58.md).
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

**APK:** download the signed APK (`znode-v58.apk`, SHA-256 in
[RELEASE-v58.md](RELEASE-v58.md)) from the
[latest GitHub Release](https://github.com/shafayet099/znode/releases/latest),
or build it yourself (below) — it takes one script. Sign in to each slot
with **email + code** (Google sign-in is blocked in WebViews). Updates
install **over** the old version — never uninstall first, or slot logins
are lost. Keep the same signing key across your own builds for the same
reason. After installing, About → "Check for updates" keeps you current.

## Build from source

Requirements: JDK 17 and Android SDK build-tools 34.0.0 + platform
android-34. Primary build is Gradle (wrapper 8.7, AGP 8.5.2); a manual
scripted `aapt2 → javac → d8 → zipalign → apksigner` build is kept as a
fallback. Full detail, including signing, is in
[GRADLE-BUILD.md](GRADLE-BUILD.md).

Binary files (logo/launcher PNGs, the vendored AndroidX WebKit /
annotation jars, the Gradle wrapper jar, and the fixture suite's
org.json jar) are stored base64-encoded so the whole repo stays text.
Decode the wrapper jar once, then build:

```bash
base64 -d gradle/wrapper/gradle-wrapper.jar.b64 > gradle/wrapper/gradle-wrapper.jar
chmod +x gradlew
export ANDROID_HOME=/path/to/android-sdk  # or sdk.dir in local.properties
export ZNODE_STORE_PASSWORD='your-keystore-password'
export ZNODE_KEY_PASSWORD='your-key-password'
./gradlew :app:packageReleaseApk
# -> ./znode-v58.apk
```

Signing uses `javrimulti.keystore` (alias `javrimulti`) in the repo
root — not included, never commit it; create your own with `keytool`
(see GRADLE-BUILD.md). **Back it up and keep the passwords** — future
updates must be signed with the same key or Android will refuse to
install them over the old app. Passwords come from the environment
only, never from files in this repo.

Tests: `./gradlew :app:fixtureTest` runs the 234-case JVM fixture
suite in `tools/fixtures/` (234/234 at v58). `./gradlew
:app:lintRelease` runs lint (0 errors at v49, the last version
lint was run for; v50-v58 were built with the manual pipeline
because no Gradle distribution was available in that build
environment, so no v58 lint result is claimed). The manual fallback is
`cd app && ZNODE_KS_PASS=... ./build.sh` (see GRADLE-BUILD.md); it
decodes `app/assets-base64/` into `app/res/` and `app/deps/` itself.

## Documentation

- [ARCHITECTURE.md](ARCHITECTURE.md) — how everything works, what's done,
  what's pending
- [GRADLE-BUILD.md](GRADLE-BUILD.md) — Gradle/manual builds and signing
- [RELEASE-v58.md](RELEASE-v58.md) — v58 release notes, v46-v58
  summary, install-over warning, APK SHA-256, honest caveats
- [RELEASE-v45.md](RELEASE-v45.md) — v45 tester simulation, rollback
  limits, outsider check, APK SHA-256
- [tools/fixtures/README.md](tools/fixtures/README.md) — 234-case JVM
  fixture suite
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
Source Project). The test-only org.json jar under `tools/fixtures/` is
not part of the APK.
