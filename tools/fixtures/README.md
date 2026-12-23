# znode DOM/extraction + decision fixtures (v58, 234 cases)

Run: `./gradlew :app:fixtureTest` (preferred; builds the R class first) or `tools/fixtures/run.sh` with `ANDROID_SDK`/`ANDROID_HOME` set to an SDK with platform android-34 and JDK 17 on PATH/`JAVA_HOME` — compiles ReplyExtractor/ReplyCleaner
plus Downloads/UpdateCheck pure helpers against android.jar (stub
types only) and runs `cases.json` on the JVM. No APK build, no device.

Cases: normal structured, streaming→complete, streaming-stable
(never early), history dump, history markers, approval card,
logged-out, usage limit, long reply mentioning limits, gated
suffix fallback, DOM-quiet baseline (quiet / never quiet), plus
selector-miss shapes from the 2026-12-22 21:35 phone evidence
(both agents "reply could not be read cleanly", retry failed):
aria-variant rescue, geometry echo/baseline anchors, geometry
history dump rejected, aria history-suspect rejected,
echo-anchored suffix after re-render, echo-not-new retry
rejected, collapsed-blank multiline echo, approval beside a
structured reply never completes, working-status not a reply.
Root-cause cases (2026-12-22 log: baselineCount=0,
baselineAssistant=0, baseline-mismatch, main-url-poll; linked
session resolved to muse.ai/ main): main/non-thread link
repair decision, landed-on-main repair after grace (WAIT inside
grace), baseline-0 suffix clean, baseline-0 history reject.
Unit asserts: filename sanitise/cap, 100 MB cap constant,
release-note SHA-256 extraction, fingerprint formatting,
devDiag DOM-inventory counts with no content.

## Wiring (done in v37 integration)
- Engine POLL_JS (HeadlessTeamEngine/BaseSlotActivity) splices
  `ReplyExtractor.COMPLETION_JS` beside `MSGS_JS`, merges
  `jmCompletion(comp)` fields into the poll JSON, copies them onto
  `Snapshot.streaming/composerEnabled/sendEnabled/approval/login`
  plus ladder lists (`altAssistant`/`blocks`) and selector counts
  (`candCount/unknownCount/usersCount/mainFound`), gates
  completion with `ReplyExtractor.CompletionTracker(3)`, takes
  the pre-send baseline via `ReplyExtractor.QuietBaseline`
  (bounded extra polls, then sends with the latest snapshot),
  and surfaces `classify()` APPROVAL/LOGGED_OUT/LIMIT as plain
  member fail reasons (2-poll debounce, never as a reply).
  Extraction ladder: structured → aria variants → geometry
  blocks → gated suffix; history-suspect/baseline-lost/markers
  stop the ladder fail-closed. Diagnostics carry rung ladder +
  counts (`Result.diag()`); dev mode additionally logs
  `Result.devDiag()` raw metadata incl. DOM inventory
  (aria-label variant counts, role=log/article, testid/class
  message-like counts, main text len, composer/stop presence).
  No content in either.
- Team-link validation/repair: `TeamLinkStore.isSessionUrl` is
  strict `/thread/<id|new>`; main/non-thread stored links are
  cleared (`clearInvalid` in TeamPage, `linkDecision` re-check
  in both engines before load) and repaired via auto-setup
  fresh side chat, saving the real thread id on success. A
  link that resolves to main/non-thread past an 8s grace
  (`landedDecision`) is cleared and repaired once in-engine
  (headless + legacy); never send/extract main.
- Update flow (MainActivity.startUpdateDownload) calls
  `Downloads.expectUpdate(ctx, e.id, UpdateCheck.expectedSha256(rel.notes))`
  after `Downloads.startHttp(...)` so the release-note hash is
  checked in `Downloads.openEntry`.

## v45 Phase 7 tester simulation

18 checks in `FixtureTest.unitAsserts` (160 total) exercise the
pure `Phase7` decision helpers wired into the app: fresh
install vs existing-user onboarding, dev diagnostics hidden in
normal Settings, low-RAM trim thresholds, delete-team
mid-round cancel/drop, process-death orphan (no resend) vs
live vs legacy, update v44->v45 verified / not-newer /
signer-then-SHA refusal order, rollback honesty, offline
message, logged-out classification, migration/re-login
labels. See `RELEASE-v45.md`.

## v46-v58 additions

74 checks were added after v45 (234 total at v58): theme
normalise/resolve and Dark/Nord/Sakuga contrast, PIN lockout,
search escaping, nav stack and return targets, generation and
watchdog decisions, warm-switch/keep-warm and renderer-gone
budgets, download policy and tap capture, usage stage/terminal
feedback, silent-usage stage and identity blocking, Muse web
interaction events, and the v58 rail badge/avatar layout math
(single-line badge fit at font scales, contrast, touch targets).
The in-app self-test grew from 16 steps (v45) to 39 steps (v58).
See `RELEASE-v58.md`.
