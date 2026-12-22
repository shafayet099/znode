# znode — Architecture

How znode works, what has been built, and what is still pending.
Current version: **40.0** (pure Java, minSdk 28, targetSdk 34, no server).
In-app self-test **8/8 passed on a real phone, 2026-12-23**.

## 1. Big picture

```
┌──────────────────────────── znode APK ────────────────────────────┐
│ Main process                Slot processes (:slot1 … :slot6)     │
│ ┌──────────────────┐        ┌──────────────────────────────────┐  │
│ │ MainActivity     │        │ SlotNActivity (WebView)          │  │
│ │  rail + chat list│◄──────►│  muse.ai, own data directory   │  │
│ │  team rooms      │ files/ │  identity + avatar capture       │  │
│ │  downloads UI    │ intents│  download blob hook              │  │
│ │  About/probe     │        │  team send/extract, usage scrape │  │
│ └──────────────────┘        └──────────────────────────────────┘  │
│ Shared state: JSON files in app-private storage (atomic writes)   │
└────────────────────────────────────────────────────────────────────┘
```

There is **no backend**. znode is a postman/orchestrator on the phone: it
injects messages into each agent's Muse web composer, waits for the reply,
extracts the last assistant message, and posts it into the team room under
that agent's name.

## 2. Slots and isolation

- 6 slots maximum. Each slot is a separate Android **process**
  (`:slot1`…`:slot6`, declared in `AndroidManifest.xml`) running a subclass
  of `BaseSlotActivity`.
- In `ZnodeApp.onCreate`, each slot process calls
  `WebView.setDataDirectorySuffix("slotN")` **exactly once, before any
  WebView exists** (calling it later crashes with "WebView already
  initialized" — a real bug found and fixed in v8). The main process sets no
  suffix and never touches WebView/CookieManager.
- Result: separate cookies/localStorage per slot → independent logins that
  survive updates as long as package name, signing key, process names, and
  suffixes stay identical. Package is `com.shafayat.javrimulti` (kept from
  the first prototype for data continuity; display name is **znode**).
- Login is email + code; Google sign-in is blocked in WebViews
  (`403 disallowed_useragent`).
- **Session restore:** the last manually-visited `muse.ai/thread/...` URL
  is saved per slot and reopened on slot switch/app restart. Automated
  navigation (probe, team delivery, usage) never overwrites the restore
  point; login/auth URLs are rejected.

## 3. Identity and animated avatars

The Muse page is scraped (injected JS) for the agent's name and avatar:

- Name: top-center name element, with a blacklist for status words
  ("Idle", "Loading", …) and rejection rules for file icons/message images.
- Avatar: the Muse avatar is a `<video>` element. Layers, in order:
  1. Fetch the video source inside the page (including `blob:` URLs),
     stream it out base64-chunked through a token-armed JS bridge, validate
     mp4/webm/gif/webp, store and play looped/muted, circle-clipped.
  2. Frame capture (12 frames from video/canvas) cycled as animation.
  3. `PixelCopy` region capture frames.
  4. Static picture fallback; initial-letter fallback if the capture is
     mostly black (never a black circle).
- A gallery-chosen picture overrides the animation. Attempts are capped and
  diagnostics-deduped so scraping never spams or loops forever.

## 4. Downloads

Muse attachments are usually `blob:` URLs that only exist inside the page,
so handing the URL to Android's DownloadManager fails silently. Instead:

- An early page hook wraps `URL.createObjectURL` and keeps the **Blob object
  itself** in a bounded map (last 20); revocation is delayed and the Blob
  reference survives it.
- Capture-phase click interception + programmatic-anchor wrapping +
  same-origin iframe hooking catch download taps.
- Layered retrieval, each logged: stored Blob → `fetch` → XHR → re-click
  original anchor → alternate https link. https downloads use the slot's
  cookies (refreshed per redirect); `data:` URLs are decoded natively.
- Files land in `Downloads/znode` via MediaStore (API 29+; app external-files
  + own FileProvider on API 28). No broad storage permission.
- UI: Downloads screen (type icon, progress, cancel, retry, open/share/
  delete, APK install prompt) plus a **floating bubble** bottom-right on
  every surface — animated while downloading, ✓/✕ after, tap for a recent
  files panel, auto-hides ~10 s after finishing. Download events poke the
  bubble immediately (instant downloads still show a minimum animation).
- Length verification: truncated downloads are marked failed, never "done".
- Permissions (4 total): `INTERNET`, `ACCESS_NETWORK_STATE`,
  `POST_NOTIFICATIONS`, `REQUEST_INSTALL_PACKAGES`.

## 5. Team chat engine

### Dedicated team sessions

The core design decision: a team message must **never** be injected into
whatever 1‑1 session happens to be open. Each agent has a **dedicated team
session per team** in its own Muse account — its team notebook. The znode
team room is the master copy; znode relays between sessions.

- **Lazy auto-setup:** creating a team sends nothing. On the first team
  message, each unlinked member's slot automatically runs the probe-proven
  create flow (open chat list → "New side chat"), saves the session link,
  sends a **charter** (team name, members, roles, rules) plus your message,
  and extracts the reply. Manual linking ("Link this session to a team…")
  remains as a fallback.
- **Identity by saved link, never by name.** Muse has no reliable rename UI
  for side chats and titles are auto-generated, so sessions are identified
  by their saved URL. Same-name collisions were probe-tested: reopening the
  saved link returns the correct session, not its twin.
- **Link maturation:** a fresh session starts at `/thread/new`; after the
  first message it becomes `/thread/{id}`. The stored link is updated to the
  real id when the charter/envelope marker is seen.
- **Wrong-session sends are treated as the unforgivable error:** before
  injecting, the engine verifies the exact linked URL and an empty composer.
  Unlinked/blocked members produce an honest in-room failure; the round
  continues for everyone else.

### Modes and tasks

- **Ask team** (parallel), **Relay** (sequential, each sees previous
  replies), **@Mention** (only mentioned agents; typing `@` autocompletes,
  longest-name boundary matching so `mail@agent` doesn't hijack Ask).
- Room UI is a normal chat: bubbles, typing indicator ("agent is
  thinking…"), delivery ticks (`✓✓ 2/2 replied`), reactions, starter chips,
  per-team drafts, in-team search, long-press copy/react/retry/delete.
- **Tasks:** create, dedicate to an owner, send to owner, transfer with
  history, pinned open-task bar. Recipients are revalidated every turn (a
  queued message never goes to a removed/reset/wrong agent).
- **Round safety:** every job has an ID end-to-end; late replies from a
  cancelled round are ignored instead of answering the next question;
  orphaned pending jobs are repaired on resume; cancel always works.
- **No auto-approve:** if an agent hits a permission/question card, that
  member stalls as "waiting approval — tap to open slot".
- **Usage-aware routing is user-configured only** (ask / skip / transfer /
  always include), announced in the room; never automatic.

### Headless engine (v34–v40)

Team rounds no longer drive the visible slot pages. After a one-time
sign-in per agent (Settings → Team engine), each agent also has an
isolated WebView **profile** (AndroidX WebKit `MULTI_PROFILE`,
`EngineProfiles` / `ProfileLoginActivity`); `HeadlessTeamEngine` loads the
dedicated team session in a never-attached WebView, sends, waits for
completion (streaming-gone + stable + composer), and extracts the reply —
parallel for Ask (cap 2), sequential for Relay, no screen-jumping.
Legacy slot logins/teams are never wiped; a mixed round (some members not
migrated) falls back to the old slot screens with a plain note.

- **Fail-closed isolation:** the `MULTI_PROFILE` gate is checked with
  readback; if profiles can't be proven isolated, the engine refuses
  rather than risk a shared profile (v37).
- **Identity guard (v35):** each profile's detected agent identity is
  compared with its slot; a swap (two agents migrated into each other's
  sections) is surfaced with swap/reset instead of answering as each
  other. A pre-send identity/session canary runs before every send.
- **Clean extraction (v36–v39):** baseline + only the new assistant
  bubble, via a ladder (structured → aria variants → geometry → gated
  suffix). Old chat history is rejected; the main-chat URL is never sent
  to or extracted from. The canary passes on `/thread/*` URL + empty
  composer + no login markers + identity match (the real thread page has
  no `<main>` element — v39).
- **Link repair (v37/v40):** team links are strictly `/thread/*`-validated;
  a stored link that redirects to the main chat is repaired once, before
  anything is sent, by creating a fresh dedicated session headlessly,
  re-sending the charter, and saving the matured thread id. Never after
  send, never twice. Invalid stored links are purged on upgrade.
- **Persisted rounds:** the pending job is written before send and cleared
  on finish/cancel; an orphaned round on resume is reported
  "interrupted, nothing resent" — never auto-resent.

### Developer mode and self-test (v33/v38)

Tap the Settings logo/version 7× to unlock Developer mode (probe,
diagnostics, re-fetch) — normal Settings stays clean. **Run self-test**
runs 8 sequential checks in one tap (environment/identities, team Ask,
repeat Ask, @Mention, Relay, tiny download, dry update check, diagnostics
codes), headless-only, no auto-approve, with a redacted copy/share report
(codes + short excerpts; no tokens/cookies/URLs). v40 passed **8/8** on a
real phone (2026-12-23).

### Hardening (v37)

Origin-scoped JS bridge (`WebViewCompat.addWebMessageListener`,
`muse.ai` only, token-checked fallback; token never on `window`),
navigation allowlist (muse.ai + Google accounts stay in-WebView, other
web/mail/tel links go to the system browser, dangerous schemes blocked),
WebView debugging off everywhere, renderer-crash handling on every
WebView, backup + data-extraction rules excluding all app data from
cloud backup and device transfer, update verification by package +
versionCode + signer + SHA-256, filename bidi-strip/cap, and
approval/logged-out/limit classification instead of generic failures.

### Probe

About → "Probe: team session" runs a diagnostics-first checklist in a slot:
discover the new-session control (staged exploration: title pill → More menu
→ back to main chat → Chats list → "New side chat", with bottom-nav and
destructive controls blacklisted), create, rename attempt, save-link/leave/
reopen/verify, charter round-trip, same-name collision check. This is how
the DOM flow was proven on a real phone before the engine depended on it.

## 6. Usage rings

- Rail shows a blue used-arc + remaining arc + percentage pill per agent;
  long-press opens Used/Remaining, reset time, 7-day snapshot chart, and
  Refresh. Snapshots are cached per slot with timestamps; a failed scrape
  never erases a known value.
- The weekly percentage is **not** on the chat page. Manual Refresh runs a
  bounded navigation hunt: More menu → **Settings** row → subscription/
  usage/plan subrow → scrape %/fraction/reset → return to the session.
  Automatic scraping never navigates.
- If nothing is found the ring shows `--%`. Percentages are never faked.

## 7. Data files (app-private, atomic writes)

| File | Contents |
|---|---|
| slot store | per-slot name/role/color, pic/animation paths, restore URL, toggles |
| team store | teams, members, room history, tasks, drafts, pending jobs |
| team-link store | team+slot → dedicated session URL, source (auto/manual/probe), charter-sent flag |
| downloads.json | download entries (pruned; corruption-guarded) |
| usage store | per-slot usage snapshots for the 7-day chart |
| diagnostics log | timestamped events, no chat content/URLs/tokens |
| owner-name.txt | your display name for agents (default `Owner`) |

Cross-process writes use unique temp files + fsync + rename. Result files
are parsed before deletion. Diagnostics are capped and deduped.

## 8. UI/UX

- Discord-style rail (connected agents + add, grows to max 6) +
  Telegram-style chat list (agents and teams in one list, folder tabs,
  search, FAB for Add agent / Create team).
- Exact logo tile in the rail; clean "znode ●" wordmark in the home header.
- Lucide icons everywhere (ISC), one consistent stroke style; black/white/
  gray/blue palette sampled from the logo — no rainbow slot colors.
- Event text is a clean top-center toast pill; downloads use the bubble
  only (no toast). Long-press profile/team sheets; 48 dp touch targets;
  reduced-motion support for bubble/toast animation.
- Explicit layout heights everywhere (a bare spacer `View` once stretched
  the home header full-screen — v12–v16 saga; fixed in v16).

## 9. Build

Pure Java, no Gradle: `aapt2 → javac (11) → d8 → zipalign → apksigner`
via `app/build.sh`, JDK 17 + build-tools 34.0.0. Signing key is generated
locally on first build (password from `ZNODE_KS_PASS`) and must be kept
for update continuity. Binary assets (artwork + vendored AndroidX WebKit /
annotation jars, Apache-2.0) are stored base64 under
`app/assets-base64/` and decoded by the build script into `app/res/` and
`app/deps/`.

## 10. Status — done ✅

- 6 isolated slots, simultaneous logins proven on phone, surviving updates
- Real names/pics + animated avatars fetched and visibly moving
- Rail/chat-list/multi-team UI; normal-chat team room
- In-app downloads incl. `blob:` APKs (downloaded and installed znode
  updates from inside znode), floating bubble, panel, retry
- Floating bubble, long-press sheets, session restore (phone-confirmed)
- Probe: auto-create session, charter round-trip, collision check — passed
  on phone (v24); rename has no UI → identity by saved link
- Lazy auto-setup + link maturation (v25), unified bubble icon + usage
  Settings path (v26)
- v27 full audit: downloads.json corruption guard, team job IDs/stale-reply
  and recipient revalidation, avatar animation race, truncated-download
  verification, bubble/toast/touch-target fixes
- Usage rings phone-confirmed working (real percentages scraped)
- Owner name setting (v28, default **Owner** since v30): About field stored
  in app-private `owner-name.txt`, read by slot processes for charters,
  envelopes, and task messages; no hardcoded personal name
- In-app update check (v29–v31): manual About row; GitHub web route first
  (`releases/latest` redirect + asset list, no API rate limit), API
  fallback; three precise states — behind / on latest public release /
  ahead (dev build); APK downloads via the download engine without slot
  cookies, host-allowlisted, install only after user confirmation
- v30 tester-simulation fixes: slot reset clears identity/links/usage/
  membership, automation-conflict guards, download cancel/sweep,
  notification permission at first download, corrupt-store guards
- v33 Developer mode (7× tap unlock; probe/diagnostics out of normal
  Settings), plain team phases, retry-failed-member
- v34 headless team engine (isolated profiles, parallel Ask / sequential
  Relay, no screen-jumping); first real headless Ask clean on phone
- v35 profile identity guard with swap/reset
- v36–v40 clean extraction ladder, hardening (bridge/navigation/backup/
  update-verify), canary fix, team-link repair
- v38 in-app self-test; **v40 self-test 8/8 on a real phone
  (2026-12-23)**: environment, Ask, repeat Ask, @Mention, Relay,
  download, dry update check, diagnostics

## 11. Pending ⏳

- **More-phone proof:** headless team rounds + self-test on other
  devices/WebView versions; task transfer, multiple-team separation
- **Usage percentage:** phone-confirmed working; when a scrape finds
  nothing the ring still honestly shows `--%`
- Session rename (no Muse UI found; best-effort via "More thread actions")
- Notifications for round finished / member blocked / task events
- File forwarding between agents (manual tap default; per-team auto-forward
  opt-in designed, not built)
- Low-usage routing UI (ask/skip/transfer rules designed, not built)
- Deferred audit items: cross-process FileLock redesign, RecyclerView
  diffing/shared avatar player, per-download bridge tokens, timeline UUIDs,
  font-scale layout rework, notification-permission prompt
- **Phase 2 (optional): bridge room** — a free shared room (e.g. Supabase)
  each agent checks/posts to from its own Muse machine, enabling real
  agent-to-agent work while the phone app is closed. Needs careful security
  design; secrets never go in the room. See `docs/RESEARCH.md`.
- GitHub Release v40.0 with the signed APK attached (manual upload)
- Gradle migration as its own no-behaviour-change version; retire legacy
  `:slot` processes after proven migration
