# znode v58.0 — UI publish polish: rail badge/avatar fix (2026-12-23)

v58 fixes the rail usage badge wrapping over and cropping the
profile picture (seen on a real phone in v57, Dark and Sakuga),
plus a cross-surface clipping/contrast/touch-target pass. The
silent usage engine is untouched from v57. This release also
publishes the v46–v57 work in source form; the summary below
covers v46–v58.

## Install / update — read this first

- **Install `znode-v58.apk` OVER your existing znode. Do NOT
  uninstall first, and do NOT clear app data.** Uninstalling or
  clearing data deletes slot/profile logins, teams, and local
  data; installing over keeps everything.
- Same package `com.shafayat.javrimulti`, same signing key as
  every previous version, so Android accepts it as an update
  and logins survive.
- Fresh install: welcome guide shows once; sign in per agent
  with email + code (Google sign-in is blocked in in-app
  browsers). Existing users updating are not shown the guide.
- Phone test: install over v57 (do not uninstall, do not clear
  data), check the home rail in each theme (Dark, Nord,
  Sakuga) — profile picture fully visible, `%` badge on one
  line under it (`49%` / `100%` / `--%`), nothing cropped at
  the left edge — then Settings → Developer → Run self-test
  and share the report (expect 39/39).

## Artifact

- `znode-v58.apk` — 550,144 bytes (537 KB), versionCode 58,
  versionName 58.0, minSdk 28, targetSdk 34
- SHA-256:
  `af6150ee29d8e9b0f135b990b52a53cf422e5b414690ef387c5b1f36162b5d36`
- Same 5 permissions as v45–v57; same signing certificate as
  every previous version (cert SHA-256 begins `42af47da`,
  ends `aa5e3a`), v3 signing, 1 signer.
- Verification at build time: **234/234 JVM fixtures**
  (`tools/fixtures`), in-app self-test grown to 39 steps.
  Lint/Gradle were not run for v58 (no Gradle distribution in
  that build environment); the signed APK was produced with
  the manual pipeline (`app/build.sh` in the development tree;
  the copy in this repo is the sanitized, environment-only
  variant — signing password from `ZNODE_KS_PASS`, never
  committed).

## What changed in v58

- Rail is 72dp wide; the usage badge is a sibling **below** the
  avatar in its own row (pure layout math in `V58.java`):
  single-line, content-sized, min-width 40dp, max 64dp, cell
  height grows with font scale, so `0%`/`9%`/`49%`/`100%`/`--%`
  fit at 90/100/115/130% font sizes. Unknown usage still shows
  `--%` honestly; stale (>60m) badges are muted.
- Usage % + age lead the home-row subtitle (ellipsizing cannot
  hide the age) and the slot profile sheet; the big ring centre
  % auto-fits by measured width.
- Cross-surface fixes: home header and search input no longer
  clip at large fonts, folder tabs scroll horizontally,
  row time column fits mono `12:45 PM` at 130%, downloads and
  team text floor raised to 12sp in all themes, starter chips
  and download-bubble rows meet 48dp touch targets, agent
  top-bar and bottom switcher labels ellipsize instead of
  clipping. Text contrast >= 4.5:1 in all palettes, including
  fresh/stale badge colours (fixture-tested).

## v46–v57 summary (published with this release)

- **v46** — English only (language setting and Bangla UI
  strings removed; agent names in any language still work),
  Light theme replaced by Nord (Dark/Nord/System), every
  text/background pair contrast-checked and fixture-tested,
  full-audit fixes (backup UTF-8, search escaping, PIN lockout
  brake, 48dp targets, light-theme dialog readability).
- **v47** — One profile-first agent surface for migrated agents
  (one Recents card, fail-closed profile gate, legacy slots
  excluded from Recents), navigation stack with return-to-origin,
  headless usage coordinator with age labels, generation
  tokens/watchdogs, dirty-signature rebuilds.
- **v48** — Blank agent page fixed (empty saved URL falls back
  to Muse home; loading overlay, blank watchdog, honest error
  panel), usage stage failure codes and backoff.
- **v49** — Warm in-place agent switching (no loading screen,
  preload, parked cache); usage refresh scrolls inside the
  settings sheet and never hijacks the visible drawer.
- **v50** — Keep-warm: immediate sequential preload, warm pages
  survive leaving the agent screen, poster snapshots,
  renderer-gone recovery, stale-usage refresh on foreground.
- **v51** — Download reliability: pure download-routing policy,
  profile-cookie https/blob downloads, dedupe shows the
  existing download, corrupt metadata quarantined/rebuilt, no
  silent failure paths.
- **v52** — Download tap capture: JS bridge registered before
  first load (warm pages previously lost file taps silently),
  tap classification for file cards, immediate toast + bubble,
  9s watchdog dialog instead of nothing.
- **v53** — Usage refresh always ends with a result (success
  toast or failure dialog within ~75s, never silence);
  sheet-scoped usage parse; architecture seams extracted.
- **v54** — Sakuga Ocean Soda theme (halftone, ink borders, hard
  shadows, reduced-effects toggle) and usage visible-learn:
  opening Weekly limit yourself captures the % automatically,
  with a guided capture fallback.
- **v55** — Silent usage capture: a hidden profile page reads
  the Weekly limit without opening the agent or touching your
  screen; manual capture stays as fallback. Plus a full
  problem sweep (wrong-account usage blocked, draft-safe team
  reject, backup-import caps/redaction, and more).
- **v56** — Silent usage root fixes: on-top alpha-0.01 page
  with touch pass-through, native trusted taps on allowlisted
  controls located by JS, last-thread URL, off-screen tap
  rejection.
- **v57** — Muse Web Interaction Engine: content-free
  per-slot state (streaming/question/approval/login/usage
  booleans, counts, hashes — never message text) driving
  generic question/approval/reply-finished notifications.
  Never auto-approves or answers. Silent usage tap ladder
  with drawer/scroll proof.

## Honest caveats (not claimed proven)

- **v58 is not phone-proven yet.** It was verified by fixtures
  (234/234), the in-app self-test design (39 steps), and
  labelled preview mocks — not by a run on a real phone. The
  phone test above is the proof, as with every version.
- **Silent usage capture is not fully phone-proven.** Manual
  capture works on a real phone. Silent capture succeeded once
  in v56–v57 phone testing and failed other times (for example
  one agent captured while the other needed the manual path).
  When silent capture fails, znode says so plainly and offers
  Retry silently / Open agent & capture manually / Later — it
  never invents a percentage, and the old value with its age
  stays visible. Unmigrated (legacy-slot) agents cannot
  silent-capture from home; they get the manual path.
- Usage capture still depends on the Muse web drawer's
  Settings / Weekly limit labels; if Muse renames them, capture
  fails honestly instead of guessing.
- Known deferred items: large "god class" files remain (safe
  seams extracted, no big-bang rewrite), download blob
  streaming/backpressure, cross-origin iframe download hook,
  the rail starburst marks recent activity (not a true unread
  count — no unread data exists), scheduled team tasks run
  only while znode is open, and rollback still costs re-login
  (see RELEASE-v45.md).
- Free, on-phone only, no server, no auto-approve, no
  limit-dodging — unchanged. The v58 source is in this repo;
  the signed APK is attached to the GitHub Release (manual
  upload step).
