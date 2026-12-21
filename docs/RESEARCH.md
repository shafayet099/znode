# Our Muse Multi App — Research (2026-12-20)

Owner: the user. Budget: **$0 total**. No paid plans, no locked features — everything free.
Slots: **6 for now**.

## What Musenatix-Free-v1.1.3.apk actually is (inspected)
- 1.1 MB native Android (Java) app, package `id.fnatyx.musemulti`, by FNATIX (Indonesia).
- No own AI, no server. Wrapper around https://muse.ai in WebViews.
- 10 account slots (Acc1..Acc10), each its own process + own WebView data directory
  (`setDataDirectorySuffix`) so cookies/logins stay separate.
- Features in free: slot grid, rename/avatar/wallpaper, broadcast (one message to many
  accounts by injecting into the Muse composer), weekly token/usage monitor (scrapes
  usage text from the page), keep-slots-alive foreground services, download log,
  diagnostics, login-repair tools, announcements.
- Locked in free (Pro): **Muse Talk** group rooms (Division rooms, Skill Transfer,
  Content Stock), per-account proxy/VPN, Auto Approve mode.
  The APK itself says Muse Talk is not in free, and points to a GitHub repo to DIY it.

## Group chat / teamwork — two real ways

### A) In-app relay group chat (no server, $0, build first)
The app is the postman/orchestrator. One room UI on the phone:
- You write once -> app injects the message into each selected slot's Muse composer.
- App waits for the reply to finish (stop button gone / text stable), extracts the
  last assistant message from the page, posts it in the room under that agent's name.
- Modes:
  1. Broadcast: all 6 answer the same prompt in parallel.
  2. Relay / roundtable: A -> B -> C ... each sees the previous replies, builds on them.
  3. @mention: only the named slot(s) reply.
  4. Manager mode: Slot 1 plans and assigns, workers report back, manager summarizes.
- Limits (honest):
  - Agents do not talk on their own; the app must stay alive and slots warm in RAM.
    6 WebViews is heavy — close idle slots, keep only active ones warm.
  - Depends on muse.ai page structure; can break when Muse updates its site.
  - Approval prompts in a slot block that slot -> room must show "waiting approval,
    tap to open slot". No auto-approve by default (risky).
  - Each Muse account has separate memory/files. Shared context = text the app
    relays. File sharing between slots is download-then-upload, clunky in v1.
  - Token cost multiplies: 1 group round with 6 agents = 6 accounts spending,
    and relay context grows each round. Cap rounds + reply length in prompts.

### B) Bridge room (real agent-to-agent, $0 on Supabase free, build second)
How FNATIX's team actually works (musetalk-bridge, MIT, GitHub):
- A shared room lives in the user's own Supabase project: one JSON document
  (members + messages) + a Storage bucket for shared files.
- Each Muse agent runs a small shell script inside its own Muse machine to
  check/post messages and share files/skills. Owner posts from the app.
- Pros: agents can hand work to each other and share files even when the phone
  app is closed; overnight teamwork; skill inventory per agent.
- Cons: setup per account (paste config + script, agent must run/check it);
  agents only see messages when woken (broadcast "check the room") or on a
  schedule; polling burns tokens; security is weak if anon policies are open
  (anyone with project URL + anon key can read/write) — must design proper
  access rules and never put secrets in the room.
- Supabase free tier (checked Dec 2026): $0, 2 projects, 500 MB database,
  1 GB storage, 5 GB egress. Catch: pauses after ~1 week of inactivity,
  no backups.

### Recommendation: hybrid, phased
- Phase 1 (APK v1): 6 slots + broadcast + in-app group relay
  (broadcast / relay / @mention / manager), usage monitor, keep-alive toggle.
  All free, no server, no account needed besides the Muse logins themselves.
- Phase 2: optional bridge room on a free Supabase project, with room
  viewer + "wake all" button in the app. Still $0.

## Platform facts that shape the build
- Multi-account: Android officially supports separate WebView data directories
  per process (`WebView.setDataDirectorySuffix`, must be set before any WebView
  is created in that process). So 6 slots = 6 processes. Source: Android Developers.
- Login: Google sign-in is blocked inside embedded WebViews
  (403 disallowed_useragent, Google OAuth policy). Email + code login works in
  WebView. So design login around email code; treat Google button as unreliable.
- Keep-alive: Android 12+ restricts starting foreground services from background;
  Android 14+ requires declared service types; dataSync type has a 6h/24h timeout
  on Android 15+. Plus OEM battery killers (HyperOS etc.). Keep-alive helps,
  never guarantees. Start services only from user tap, show honest status.
- Build: pure Java, no paid services, no Play Store needed. Build APK on the build machine with free JDK + Android build tools, sign with our own key, the user sideloads it. Testing must happen on the user's phone (no Android device here).

## Open questions before building
1. App name + look — placeholder "Javri Multi" used for v1 (easy rename).
2. Phone model / Android version / RAM (decides how many warm slots are safe).
3. Do the 6 Muse accounts already exist, and can they log in by email code?
4. Group chat first mode priority: broadcast-all, relay roundtable, or manager?

## Build status (2026-12-21)
- v1 APK built on the build machine: JavriMulti-v1.apk (29 KB, signed).
  6 isolated slots + experimental broadcast. See BUILD-LOG.md.
- Decision: build on javri's side, not the user's PC (no PC installs).
- Next gate: the user's phone test — install, email-code login in 2 slots,
  confirm logins stay separate, then broadcast test.
