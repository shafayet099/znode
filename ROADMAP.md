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
- Developer mode + one-tap in-app self-test — **8/8 passed on a real
  phone, 2026-12-23**

## Built, still being proven on real phones
- Headless team reliability across more devices / WebView versions
  (self-test 8/8 on the developer's phone; more phones = more proof)
- 7-day usage chart over longer use
- v27–v37 audit/hardening fixes on more devices

## Planned
- Keep publishing signed APKs as GitHub Releases (v40.0 next)
- Gradle migration as its own no-behaviour-change version, then retire
  the legacy `:slot` processes after proven migration
- More team-chat polish: reactions, pinned tasks, routing rules
- Better first-run setup and recovery messages
- Accessibility and small-screen layout pass
- Optional export/import of znode settings (never logins or cookies)

## Deliberately not planned
- Auto-approving agent permission cards
- Rotating accounts to dodge usage limits
- A znode server, account system, ads, or paid plans
