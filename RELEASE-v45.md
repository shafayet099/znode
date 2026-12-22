# znode v45.0 — Phase 7 release hardening (2026-12-23)

Release-hardening build on top of v44 (phone self-test 16/16).
No new feature surface: the existing v44 decisions for the
tester/outside-user scenarios below were extracted into pure
helpers (`Phase7.java`, no Android imports), wired back into the
same call sites with identical strings/codes, and covered by
JVM fixtures. One user-facing addition: a Guides row,
"Updates & rollback", stating the rollback limits plainly.
Self-test is unchanged at 16 steps.

## Install / update

- Install `znode-v45.apk` **over** v44 — never uninstall first,
  or slot/profile logins and teams are lost.
- Same package `com.shafayat.javrimulti`, same signing key as
  every previous version, so Android accepts it as an update
  and logins survive.
- Fresh install: welcome guide shows once; sign in per agent
  with email + code (Google sign-in is blocked in in-app
  browsers). Existing users updating are not shown the guide.
- Phone test: install over v44, Settings → Developer (tap
  logo/version 7× if needed) → Run self-test → share report
  (expect 16/16). No emulator proof exists; the phone
  self-test is the proof, as with every version.

## Tester simulation (fixtures, `tools/fixtures`)

160/160 passed (142 prior + 18 new Phase 7 checks), each
exercising the real decision helper wired into the app:

| Scenario | Behaviour locked by fixture |
|---|---|
| Fresh install | No named agent + guide unseen → onboarding shows |
| Update from v44 | Named agents present → guide auto-marked seen, never nagged; v44→v45 install decision `verified` |
| Logged out | Login page classified `LOGGED_OUT`, never treated as a reply; canary `login-marker` fails closed |
| Offline | Plain "No connection. Check your internet and try again." — nothing queued or silently retried |
| Low RAM | Trim < critical: nothing; ≥ critical (15): WebView cache clear only (logins kept); ≥ UI-hidden (20): also `freeMemory` |
| Delete team mid-round | Only that team's waiting slot is cancelled and its pending job dropped; deleting another team cancels nobody; invalid waiting slot is safe |
| Process death | Headless job with no live engine → orphaned, cleared, **never resent**, timeline says so; live same-job round untouched; legacy jobs keep result-file/timeout checks |
| Migration / re-login honesty | Labels stay exact: "legacy only — migrate for team engine" (not claimed migrated; one-time profile sign-in still needed), "check identity" on mismatch, "profile ready" only when migrated |
| Rollback | See below — downgrade is not an install-over |
| Dev diagnostics | Whole Developer section (probe, diagnostics log, self-test, signing fingerprint) hidden in normal Settings until developer mode is on |

Update-install refusal order is also fixture-locked and
unchanged from v44: `not-newer` → `signer-mismatch` →
`sha256-mismatch` → `verified`, with the same plain messages.

## Rollback note (honest limits)

Android will not install an older versionCode over a newer
one, and znode's own update check refuses not-newer APKs.
There is no clean in-place downgrade. Rolling back means:
export a backup first (Settings → Export backup — teams/
tasks/settings only, never logins), uninstall, install the
old APK, import the backup, and sign in to each agent again
(legacy slot and migrated profile alike). The backup does
not restore sign-ins. This is now also stated in-app under
Settings → Guides → "Updates & rollback".

## Outsider check (verified here, 2026-12-23)

- Badging: `com.shafayat.javrimulti`, versionCode 45,
  versionName 45.0, minSdk 28, targetSdk 34, label `znode`.
- Permissions (5, unchanged from v44): INTERNET,
  ACCESS_NETWORK_STATE, POST_NOTIFICATIONS,
  REQUEST_INSTALL_PACKAGES, USE_BIOMETRIC.
- Manifest: `allowBackup=false`, `usesCleartextTraffic=false`,
  no `debuggable` (release), only MainActivity exported;
  `:slot1`–`:slot6` + ProfileLoginActivity not exported;
  backup/data-extraction rules present.
- Signing: apksigner verifies, v3 only, 1 signer, cert
  SHA-256 `42af47da523771b03b425cd2597c88ce5d4ea8a6b7038975aa21940f80aa5e3a`
  — identical to v44.
- APK contents: single `classes.dex`, resources, launcher
  icons; no keystore, no credentials, no extra payloads.
  Dex contains the Phase 7 decision codes. Source scan: no
  hardcoded owner name outside the package id.
- Lint: 0 errors, 181 warnings (same count as v44).
- Gradle: `./gradlew :app:packageReleaseApk :app:fixtureTest
  :app:lintRelease` — BUILD SUCCESSFUL (see GRADLE-BUILD.md).
  Signing passwords came from the environment at build time
  only; none are in this document or the APK.

## Artifact

- `znode-v45.apk` — 417,476 bytes (408 KB)
- SHA-256: `7c18f9e4e2e059224ce9c09b049cfa28fb6de5dea0c568df1e82d2177ad78948`

## Known limits (not claimed fixed)

- No emulator/device proof in this environment; v45 phone
  self-test (16/16 expected) is still the owner's to run.
- Legacy slot processes are still kept as fallback; migration
  proof remains the owner's 2 agents.
- Scheduled team tasks still run only while znode is open;
  rollback still costs re-login (above). Free, on-phone only,
  no server, no auto-approve, no limit-dodging — unchanged.
- The v45 source is published in this repo; the signed APK is
  attached to the GitHub Release (manual upload step).
