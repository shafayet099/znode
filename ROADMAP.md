# Roadmap

Status is honest: built does not always mean phone-proven. See
[ARCHITECTURE.md](ARCHITECTURE.md) for detail.

## Working / phone-proven
- 6 isolated Muse slots with persistent logins
- Agent names, profile pictures, and animated avatars
- Telegram/Discord-style home: rail, chat list, teams, search, folders
- In-app downloads, including blob attachments and APK install
- Floating download bubble, long-press sheets, session restore
- Usage rings with real percentages
- Owner name setting (defaults to **Owner**)
- In-app "Check for updates" with precise behind/latest/ahead wording
- Headless team engine (Ask / Relay / @Mention, no screen-jumping) with
  identity guard, clean extraction, and team-link repair
- Developer mode + one-tap in-app self-test — **8/8 at v40, 13/13 at
  v43, 16/16 at v44, on a real phone, 2026-12-23**
- Gradle build (v41, no behaviour change) with the manual script kept
  as fallback; JVM fixture suite since grown to 234 cases at v58
- Data layer (v42): SQLite mirror, global search, Monitor,
  export/import backup (never logins)
- Team power (v43): roles/manager, Broadcast, shared files, task
  lifecycle, manager summary, scheduled tasks while the app is open
- Polish/security (v44): app lock, shortcuts, notifications with quiet
  hours, login health/storage, themes, Bangla core labels, onboarding

## Built, still being proven on real phones
- v58 UI publish polish — 39-step self-test, fixtures 234/234;
  v58 phone run still to confirm (see RELEASE-v58.md)
- Silent usage capture (v55-v57) — manual capture phone-proven;
  silent capture succeeded once and failed other times, with a
  plain manual fallback; still being proven
- Headless team reliability across more devices / WebView versions
- 7-day usage chart over longer use
- Audit/hardening fixes on more devices

## Planned
- Keep publishing signed APKs as GitHub Releases (v58.0 next)
- Retire the legacy `:slot` processes after proven migration on more
  agents/phones (kept as fallback for now)
- More team-chat polish: reactions, pinned tasks, routing rules
- Better first-run setup and recovery messages
- Accessibility and small-screen layout pass

## Deliberately not planned
- Auto-approving agent permission cards
- Rotating accounts to dodge usage limits
- A znode server, account system, ads, or paid plans
- Background/scheduled work while the app is closed (no server, and
  scheduled team tasks say so plainly in the UI)
