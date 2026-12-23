# Changelog (summary)

Full build-by-build log was kept during development; this is the short version.

- **v58** — UI publish polish: rail usage badge no longer wraps
  over or crops the profile picture. The badge is now a
  single-line sibling below the avatar in a wider (72dp) rail,
  sized by pure layout math (`V58.java`) that fits `0%`/`9%`/
  `49%`/`100%`/`--%` at font scales up to 130% in Dark, Nord,
  and Sakuga; usage % + age lead the home-row subtitle and the
  profile sheet, the big ring % auto-fits, and a cross-surface
  pass fixed clipped headers, tabs, rows, download bubble,
  team text floor (12sp), and 48dp touch targets. Silent usage
  engine untouched. Self-test 39 steps, **234/234 JVM
  fixtures**. APK SHA-256:
  `af6150ee29d8e9b0f135b990b52a53cf422e5b414690ef387c5b1f36162b5d36`.
  **Not phone-proven yet.** Detail: [RELEASE-v58.md](RELEASE-v58.md).
- **v57** — Muse Web Interaction Engine: per-slot state machine
  + event bus over visible/warm/headless/silent pages
  (MutationObserver + poll fallback). Snapshots are
  content-free booleans/counts/hashes only — message text never
  reaches native code, logs, or notifications. Generic
  question / approval / reply-finished / login notifications
  with quiet hours and foreground suppression; tapping opens
  the exact thread; never auto-approves or answers. Silent
  usage gained a per-stage tap ladder with drawer/scroll proof.
  Self-test 38 steps, fixtures 233/233. Not phone-proven yet.
- **v56** — silent usage root fixes: the hidden page moved on
  top at alpha 0.01 with touch pass-through (a fully occluded
  page could pause drawer/sheet animation), JS only locates
  allowlisted controls and native trusted touches tap them,
  the slot's last thread URL loads instead of home, and
  off-screen coordinates are rejected. Self-test 37 steps,
  fixtures 231/231.
- **v55** — silent usage capture + full problem sweep: a hidden
  profile WebView reads the Weekly limit without opening the
  agent, hijacking the drawer, or touching the visible page;
  manual capture remains as fallback after repeated silent
  failures. Sweep fixes: wrong-account usage blocked, team
  wrong-account reject no longer eats the draft, app-lock stale
  flag, backup-import caps/redaction, dead-activity callbacks,
  notification-permission honesty, 12sp text floor. Self-test
  35 steps, fixtures 227/227.
- **v54** — Sakuga Ocean Soda theme (halftone, ink borders, hard
  shadows, coral/ocean, reduced-effects toggle, contrast-checked
  palettes) + usage visible-learn: navigating to Weekly limit
  yourself captures the % automatically, with a guided
  "Open agent & capture" fallback flow. Self-test 33 steps,
  fixtures 221/221.
- **v53** — usage terminal feedback: manual refresh always ends
  in a success toast or a failure dialog (Retry / Open agent /
  Later) within ~75s, never silence; sheet-scoped usage parse
  with hashed inventory logging. Architecture seams extracted
  (navigation stack, WebView factory, downloads facade, identity
  capture, team job coordinator, bridge/hook builders).
  Self-test 31 steps, fixtures 216/216.
- **v52** — download tap capture root fix: the JS bridge is
  registered once per WebView before first load (warm-adopted
  pages previously had no native bridge, so file taps vanished
  silently); honest bridge results, capture-phase tap
  classification for file cards/buttons, immediate toast +
  bubble, and a 9s watchdog dialog instead of nothing.
  Self-test 30 steps, fixtures 210/210.
- **v51** — download reliability: pure `DownloadPolicy` routing
  (profile-cookie https/blob/data), 60s touch window, dedupe
  shows the existing download, popup download listener,
  corrupt download metadata quarantined and rebuilt, cancel is
  immediate, no silent failure paths. Self-test 29 steps,
  fixtures 203/203.
- **v50** — keep-warm: preload starts immediately and
  sequentially (the old idle timer starved), leaving the agent
  screen no longer drops warm pages (only critical memory
  pressure does), poster snapshots while a page warms,
  renderer-gone recovery, and stale (>60m) usage refresh for
  all migrated agents on foreground. Self-test 28 steps,
  fixtures 198/198.
- **v49** — warm switch + usage drawer/sheet fix: switching
  agents swaps warm profile WebViews in place (no loading
  screen, preload of the other agent, parked cache on finish);
  usage refresh scrolls inside the settings sheet instead of
  the chat behind it and never hijacks the visible drawer.
  Self-test 27 steps, fixtures 192/192.
- **v48** — blank agent page fixed (empty saved URL fell back
  to Muse home, loading overlay with blank watchdog and an
  honest error panel that says logins are safe) + usage stage
  failure codes and backoff. Self-test 25 steps, fixtures
  186/186.
- **v47** — root-fix milestone: one profile-first agent surface
  for migrated agents (one Recents card, fail-closed profile
  gate, legacy slots excluded from Recents), navigation stack,
  headless usage coordinator with age labels, generation
  tokens/watchdogs, dirty-signature rebuilds. Self-test 23
  steps, fixtures 184/184.
- **v46** — full audit + English only + Nord theme: language
  setting and Bangla UI strings removed, Light theme replaced
  by Nord (Dark/Nord/System), every text/background pair
  contrast-checked >=4.5:1 and fixture-tested, plus audit
  fixes (backup UTF-8, search escaping, PIN lockout brake,
  48dp touch targets, dialog readability on light themes).
  Self-test 16 steps, fixtures 167/167.
- **v45** — Phase 7 release hardening: no new feature surface. The v44
  decisions for tester/outside-user scenarios (fresh install vs update,
  logged-out, offline, low RAM, delete-team-mid-round, process death —
  orphaned rounds reported, never resent — migration/re-login honesty,
  rollback limits, developer diagnostics hidden in normal Settings)
  were extracted into pure helpers (`Phase7.java`, no Android imports),
  wired back into the same call sites, and locked by fixtures:
  **160/160 JVM fixtures**, lint 0 errors / 181 warnings. One
  user-facing addition: a Guides row, "Updates & rollback", stating
  that Android will not downgrade in place (export backup, uninstall,
  install old APK, import, sign in again). Self-test unchanged at 16
  steps; v44 self-test was **16/16 on a real phone**, v45 phone
  self-test is the same 16 steps. APK SHA-256:
  `7c18f9e4e2e059224ce9c09b049cfa28fb6de5dea0c568df1e82d2177ad78948`.
  Detail: [RELEASE-v45.md](RELEASE-v45.md).
- **v44** — Phase 6 polish/security/reach: optional app lock (PIN 4–8
  digits stored only as a salted SHA-256 hash, biometric unlock with
  PIN fallback, lock timing; new `USE_BIOMETRIC` permission, 5 total),
  dynamic shortcuts per agent/team, grouped team notifications with
  quiet hours, login-health & storage screen (clear caches only,
  logins kept), dark/light/system themes, Bangla/English core labels,
  font-size options, first-run onboarding (existing users auto-marked
  seen), accessibility pass. Legacy slot processes kept as fallback.
  Self-test 16 steps, **16/16 passed on a real phone**. Fixtures
  142/142, lint 0 errors / 181 warnings. APK SHA-256:
  `9580e388b9bc948aff232a2bef77d41670125c80c7dc9f2a0fa9d67c0333b070`.
- **v43** — export fix + Phase 5 team power: tokenised secret-key
  matching so ordinary words in a backup note/timeline no longer fail
  the export dry check, with deep strip/redaction of real secrets
  (bearer tokens, assignments, session links, secret query params) at
  any depth. Team roles/divisions + manager in the charter,
  role-suggestion chips, Broadcast mode, shared team files (manual
  forward default, announced auto-forward opt-in), task lifecycle
  queued/working/blocked/verify/done, optional manager summary,
  scheduled team tasks (run while znode is open). Self-test 13 steps,
  **13/13 on a real phone**. Fixtures 135/135, lint 0 errors. APK
  SHA-256:
  `91acb486aa686f536737c242ed8196c6b78e87dc5d40f7fb40703ea563110b3c`.
- **v42** — Phase 4 data layer: SQLite mirror (`DataDb`) of the JSON
  stores with full-text search — JSON stays the source of truth and a
  database failure never blocks the app. Global search sheet, Monitor
  (counts, 7-day activity, usage history), export/import backup
  (teams/tasks/timelines/settings only, never logins/cookies/session
  links/tokens; import merges with fresh ids), approval tap-through
  from a blocked member pill to that agent. Self-test 11 steps
  (10/11 on phone; the one failure was the export dry-check false
  positive fixed in v43). Fixtures 122/122, lint 0 errors. APK
  SHA-256:
  `c3825dffb69bc15a4d29ca5e89576924972d7038b5df7e3103503ab739d4c1c7`.
- **v41** — Gradle migration, no behaviour change: Gradle wrapper 8.7 +
  AGP 8.5.2 primary build on the unchanged layout, manual
  `app/build.sh` fallback kept working, AndroidX WebKit as a Maven
  dependency with transitives excluded to preserve the v40 runtime
  dex, signing passwords from the environment only. Dex identical to
  v40 plus two empty library `R` classes; same package, permissions,
  and signing certificate. Self-test **8/8 on a real phone**.
  Fixtures 116/116, lint 0 errors. APK SHA-256:
  `05c2c56620e22ddcaaac2cfff07dcf70d259232ea73120386e793966b15e20f7`.

- **v40** — team-link repair: a saved team-session link that redirects to
  the main chat in the headless profile is now repaired once, before
  anything is sent, into a fresh dedicated session (charter re-sent, real
  thread id saved); invalid stored links are purged on upgrade. **In-app
  self-test 8/8 passed on a real phone (2026-12-23)** — environment, team
  Ask, repeat Ask, @Mention, Relay, download, dry update check, diagnostics.
  APK SHA-256:
  `38baace9aed6009a3fc22d11bc411c5173276b91ba99136cd6127406d629ebd1`.
- **v39** — canary fix: the real Muse thread page has no `<main>` element,
  so the pre-send canary now passes on `/thread/*` URL + empty composer +
  no login markers + identity match; DOM shape is diagnostics-only.
  Extraction stays fail-closed (history rejected, main chat never touched).
- **v38** — in-app self-test: Developer mode → **Run self-test** runs 8
  sequential checks (environment/identities, team Ask, repeat Ask,
  @Mention, Relay, tiny download, dry update check, diagnostics codes)
  with a redacted copy/share report. Headless-only, no auto-approve.
- **v37** — hardening + extraction ladder + link repair: fail-closed
  `MULTI_PROFILE` gate with readback, pre-send identity/selector canary,
  renderer-crash handling on every WebView, persisted rounds (interrupted
  rounds are reported, never auto-resent), backup/data-extraction rules
  excluding all data, origin-scoped JS bridge (`muse.ai` only) with token
  fallback, navigation allowlist, WebView debugging off, update
  verification by package + versionCode + signer + SHA-256, filename
  bidi-strip/cap, approval/logged-out/limit classification, dev cert
  fingerprint + keystore-backup reminder.
- **v36** — clean reply extraction: baseline + only the new assistant
  bubble; old main-chat history dumped as a reply is rejected, main-chat
  sends abort (fail-closed).
- **v35** — profile identity guard: detected identity per migrated profile,
  swap/reset when two agents were migrated into each other's sections.
- **v34** — Phase 2 headless team engine: team delivery in isolated
  WebView profiles (parallel Ask, sequential Relay), no screen-jumping,
  one-time sign-in per agent via Settings → Team engine; legacy slot
  logins/teams are never wiped, mixed rounds fall back with a plain note.
  First real headless team Ask worked with clean bubbles.
- **v33** — Developer mode: tap Settings logo/version 7× to unlock
  probe/diagnostics; clean Settings for normal users; plain team phases,
  retry-failed-member, precise timeouts.

- **v32** — UI/UX polish pass: the "+" button opens a rounded **New**
  bottom sheet (**Add agent** with Lucide `user-plus`, **Make team** —
  renamed from "Create team" — with stacked agent avatars / Lucide `users`);
  Settings groups controls first (**You & updates / App / Advanced**) and
  tucks all manuals into one **Guides** folder (Lucide `book-open`) with
  expandable sub-sections; every dialog/menu is now a rounded icon sheet
  via a shared `Ui` helper (team/download/slot/mode/picker menus, styled
  inputs and checkboxes). Official Lucide icon paths only — no hand-drawn
  icons or logos.
- **v31** — precise update-state wording: "behind / on the latest public
  release / ahead (dev build)" are now three distinct states with dynamic
  version numbers, so a build newer than the latest public release never
  claims to *be* that release. Wording audit: installed-version labels are
  dynamic, "connected/online" claims softened to what the app can actually
  prove ("agent set up", "opened recently"), team ticks say "turns finished".
- **v30** — tester-simulation audit fixes: default owner name is the neutral
  **Owner** (prefilled, clearing resets to it); update check tries the
  GitHub web route first (no API rate limit) with the API as fallback;
  fresh-install ghost team room, Bangla agent names, slot reset now clears
  identity/links/usage/membership, guards for actions during a team round,
  download cancel/sweep fixes, notification permission requested at first
  download, Google sign-in hint (use email + code), corrupt-store guards,
  small-screen caps. Usage rings phone-confirmed working.
- **v29** — in-app update check: About → "Check for updates" (manual only)
  reads the latest public GitHub release, compares versions, and can
  download the APK through the download bubble (no slot cookies, host
  allowlist, size verified when known) with an install prompt only after
  you confirm.
- **v28** — removed the hardcoded owner name: About → "Your name (shown to
  your agents)" is stored locally and used in charters/envelopes/tasks;
  neutral wording when unset (v30 made the default **Owner**).
- **v27** — full audit fixes: downloads.json corruption guard, team job IDs /
  stale-reply protection, recipient revalidation, avatar animation race,
  truncated-download verification, bubble/toast/touch-target polish.
- **v26** — one unified download-bubble icon everywhere; usage discovery via
  More → Settings → subscription row; toast pill clear of the top bar.
- **v25** — lazy auto-setup of dedicated team sessions on first team message;
  session-link maturation (`/thread/new` → `/thread/{id}`); usage menu-text
  scanning; best-effort rename via chat-list actions.
- **v24** — probe finds "New side chat" via the Chats list (create + charter
  + collision proven on phone); bubble stays 10 s; top-center toast pill;
  no download toasts.
- **v23** — Lucide icons everywhere; lighter bubble; UI polish.
- **v22** — probe targeting fix (never taps bottom-nav); bubble poked
  immediately so instant downloads still animate.
- **v21** — deep probe (control inventory + staged exploration); manual
  session linking; team delivery only into linked dedicated sessions.
- **v20** — floating download bubble + files panel; long-press profile/team
  sheets; per-slot session restore; usage discovery attempts.
- **v19** — download fix: early `createObjectURL` hook keeps the Blob itself;
  layered retrieval; retry. In-app APK downloads proven on phone.
- **v18** — session probe + usage rings (rail arc, % pill, 7-day chart).
- **v17** — in-app download engine (https/blob/data), Downloads screen,
  `Downloads/znode`, APK install support.
- **v16** — fixed start-menu regression (spacer View stretched header
  full-screen in v12–v15).
- **v12–v15** — wordmark-only home header; layout regression hunt.
- **v11** — exact logo tile asset; animated avatar capture (blob video →
  frames → PixelCopy), proven moving on phone.
- **v10** — team room redesigned as a normal chat (bubbles, typing,
  @mention autocomplete, starter chips, pinned tasks).
- **v9** — rail = connected agents + add; multiple named teams; bottom-sheet
  profile editor; bobbing animation removed.
- **v8** — data-directory suffix set once per process (crash fix); avatar
  capture priority; honest online/team membership.
- **v7** — Telegram/Discord-style layout: rail, chat list, team room.
- **v6** — launcher icon spacing; avatar capture expansion; name blacklist.
- **v5** — strict black/white/blue palette; identity scraping; diagnostics
  log + crash handler.
- **v4** — renamed to **znode** with supplied logo/theme; review fixes.
- **v3** — editable profiles, gallery pics, first team tab (Ask/Relay/
  @Mention), task board.
- **v2** — broadcast removed; stability hardening; bottom navigation.
- **v1** — 6-slot home, per-slot processes/data dirs, muse.ai WebViews;
  simultaneous logins proven on phone.
