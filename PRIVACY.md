# Privacy

- **No znode server.** znode does not run a backend and has no znode account.
- **Logins stay on the phone.** Each slot is an isolated Android WebView data
  directory; cookies and Muse sessions are stored by Android WebView in the
  app's private storage.
- **No analytics or ads** are built into znode.
- **Diagnostics** are local. The built-in log is designed to exclude chat
  content, URLs, and tokens, and is only shared if you copy/share it yourself.
  The Developer-mode self-test report is likewise redacted (codes and short
  excerpts only); running the self-test sends a few short test messages to
  your own agents' dedicated team sessions, after a confirm dialog.
- **No cloud backup of app data.** Backup and device-transfer rules exclude
  all znode data (slot logins included), WebView debugging is off, and the
  in-page JS bridge only accepts calls from `muse.ai` pages.
- **Downloads** you start are saved to `Downloads/znode` on your device.
- **Search, Monitor, and backup stay local.** The SQLite mirror, global
  search, and Monitor counts live in app-private storage. Exporting a
  backup writes only teams, tasks, timelines, and plain settings to a
  file you choose — never passwords, logins, cookies, session links,
  or tokens — and importing merges without overwriting existing teams.
- **App lock is local.** The optional PIN is stored only as a salted
  hash; biometric unlock is handled by Android. Nothing is sent
  anywhere to unlock.
- **Notifications and scheduled tasks are local.** Team
  finished/blocked notifications respect quiet hours; scheduled team
  tasks run only while znode is open. Shared team files are forwarded
  only to the agents you pick (auto-forward is an announced opt-in).
- **Update check** is manual only: tapping About → "Check for updates"
  contacts GitHub to read the latest public release. No slot cookies or
  account data are sent, and nothing is downloaded or installed without
  your confirmation; a downloaded update is verified by package,
  versionCode, signer, and SHA-256 before install is offered.
- Muse itself is provided by Meta; your use of muse.ai inside znode is
  subject to Meta's own terms and privacy policy.

Uninstalling znode removes its private slot data. Installing an update over
the old version keeps it.
