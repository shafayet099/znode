# Changelog (summary)

Full build-by-build log was kept during development; this is the short version.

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
