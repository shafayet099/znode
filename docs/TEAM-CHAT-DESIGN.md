# znode Team Chat — Whole Process Design

Status: discussion/research, updated 2026-12-21 evening after the user's
second round of decisions. Locked ✅ / open ❓. Nothing here is built yet
beyond the existing unproven Ask/Relay/@Mention engine (types into
whatever session is open — to be replaced by dedicated sessions).
Boundaries: 6 slots max, $0 total, no auto-approve, no auto-rotation to
dodge weekly limits, honest statuses, black/white/blue palette.

## Locked decisions
- ✅ Dedicated team session per agent per team.
- ✅ Session name = the team name itself (e.g. `Agency`), not prefixed.
- ✅ Lazy setup: sessions are created on first team message, not at team
  creation (see §6).
- ✅ First message in that session = team charter (members, roles, rules).
- ✅ Session = agent's team notebook; 1-1 chat stays clean.
- ✅ znode team room = master copy; znode is the postman between sessions.
- ✅ Modes: Ask team (independent), Relay (sequential, sees previous),
  @Mention (only named). Tasks dedicated to an owner.
- ✅ No auto-approve. Approval/question cards stall that member; znode
  shows "waiting approval — tap to open slot".
- ✅ Usage rings approved as designed: Settings toggle, rail ring +
  used % at bottom of pic, long-press = details + 7-day chart from
  znode snapshots, cached with timestamp, unknown = `--%`.
- ✅ Low-usage transfer/skip is NOT automatic. It is a per-team,
  per-member option the user configures (see §2).
- ✅ Per-agent queue applies to team messages only, never 1-1 chat (§10).
- ✅ Notifications: round finished, member blocked/approval, task done (§11).
- ✅ Honest statuses only: queued / sending / waiting / replied / blocked /
  failed / unknown. Never fake a reply or a percentage.
- ✅ Session-creation mechanics are unproven and will be phone-tested
  with a probe build before the engine depends on them (§1).

---

## 1. Session creation mechanics — probe test plan

Unknowns: can znode, inside a slot's muse.ai page, (a) create a new
session, (b) rename it to the team name, (c) capture a stable link/id,
(d) later reopen exactly that session and verify identity before sending?

### Probe build (small, diagnostics-first, one slot)
A hidden "Probe: team session" action in About/Diagnostics, run manually
by the user on one slot (javri first). Steps, each logged with outcome:
1. **Discover:** JS scans the page for candidate controls — buttons/links
   whose text/aria-label matches new chat/session patterns; logs tag,
   text, aria-label, size, position (no chat content). Also logs current
   URL shape (path pattern only, ids redacted in shared log? ids are
   needed locally; keep full URL in-app, redact on share).
2. **Create:** tap the best candidate programmatically; wait; log new URL,
   whether composer is empty/fresh, whether a session list entry appeared.
3. **Rename:** look for rename affordance (title click, ⋮ menu on the
   session row, edit icon); try setting name to a test name
   (e.g. `Agency`); log which path worked or "no rename UI found".
4. **Save + verify:** store URL/id; navigate away to another session;
   reopen saved link; verify (URL match + title match if renamed +
   charter marker message present after step 5).
5. **Charter round-trip:** send a short test charter envelope, wait for
   reply, extract it. This also proves reply extraction on a known page.
6. **Repeat on second slot** (furi) to check the flow is not account-specific.
7. **Collision check:** create a second session with the same name;
   confirm znode still opens the saved link, not the name twin (§12).

### Fallbacks, in order
- Rename impossible → session keeps Muse's auto title; znode shows team
  name itself and identifies the session only by saved link/id. Acceptable.
- Create impossible via DOM → the user creates the session manually once
  per member; znode "link existing session" flow: he opens it, taps
  "Use this session for team X", znode saves the link. One-time cost.
- Link unstable (URL changes) → store session id + title + charter marker;
  re-find by scanning session list for marker; if not found, honest
  "session lost — re-link" state, never send into a guessed session.
- Verification before every send is mandatory regardless: wrong-session
  send is the one unforgivable error. If identity cannot be verified,
  do not send; status `blocked: session not verified`.

Diagnostics rule (from past crashes): log candidate elements and
accept/reject reasons, bounded and deduped, no chat content, copy/share
from About. Probe results decide the real design; do not build the
engine on assumed DOM.

## 2. Low-usage policy — per team, per member, user-configured

the user's rule: transfer/skip must not be automatic; he selects in team
options what happens for each agent.

### Policy options per member (team options screen)
For each member of a team, one of:
- **Ask me each time** (default) — warning dialog before the round/task:
  Continue / Transfer to… / Skip / Cancel.
- **Skip this agent when low** — member is excluded from that round;
  room shows "furi skipped (used 88%, your team rule)"; they get a digest
  next time they participate.
- **Transfer to a chosen agent** — the user pre-picks the substitute
  (must be a team member); task/round slot goes to them; room shows
  "transferred furi → javri (used 88%, your team rule)".
- **Always include** — no warning for this member (he accepts the spend).

Settings: global default policy + threshold, overridable per team,
overridable per member. Threshold ❓ (proposed used ≥80%, §13).
Policy applies to Ask/Relay/@Mention/task sends. @Mention of a low agent
with "skip" policy still asks (he explicitly named them — explicit intent
beats policy; show warning with Continue/Cancel only).

### Honest boundary discussion
- This is user-configured routing, set in advance by the user, visible in
  the room every time it fires, and changeable anytime. It is not znode
  silently rotating accounts to dodge limits: no account is used that he
  didn't put in the team, no policy exists that he didn't choose, and the
  default is "ask me".
- Still, a pre-set "transfer to X when low" does move work to a fresher
  account without a fresh tap. To stay clearly inside the agreed boundary
  (managing accounts + teamwork, not limit-dodging): transfer target must
  be a team member with a role reason to take the task, every firing is
  announced in-room, and znode never chains transfers (if substitute is
  also low → ask the user, don't cascade). If the user prefers stricter,
  remove the pre-set transfer option and keep only Ask/Skip. ❓ his call.
- Usage data may be stale (cached). Policy decisions show the cache age:
  "used 88% (updated 3h ago)". If usage unknown (`--%`), policy does not
  fire; round proceeds with a small "usage unknown for furi" note.

## 3. Tasks — deeper design

### Lifecycle / states
`draft → queued → sent → working → (blocked | done | failed)`,
plus `transferred` (history event, task continues under new owner) and
`cancelled` (by the user). Every transition timestamped in task history.
znode never marks done itself: done requires owner reply extracted, or
the user manually marks done (labelled "marked done by you").

### Creation
- From team room: "+ Task" button, or long-press any chat message →
  "Make task" (prefills text, links source message).
- Fields: title, details, owner (member picker with usage % shown),
  optional due date/time, optional priority (normal/high), optional
  "verify by" second member (feedback loop, §8).
- Send now or save as draft/pinned-only. Sending uses the task envelope
  `[znode task #id | Team] …` into owner's team session (lazy session
  setup applies if first contact).

### Working, proof, blocked
- Owner's replies to the task envelope attach to the task card; files in
  the reply are downloadable (v17 engine) and listed as proof/result
  attachments on the card.
- Blocked: approval/question card, explicit "blocked" reply, extraction
  failure, or no reply after a the user-set wait → card shows reason +
  actions: Open slot / Nudge (sends one short follow-up, manual tap) /
  Transfer / Cancel. No auto-nudging (token + spam).
- Progress feedback: charter asks agents to reply in short status lines
  for tasks (started / working: … / blocked: … / done: …). znode displays
  the latest as card subtitle; it does not invent progress between replies.

### Due dates / reminders
- Local only (no server): due time stored in znode; reminder notification
  at due time and optionally 1h before, only if task not done. If phone
  was off/killed, reminder fires late on next app open, labelled late.
  Exact-alarm permission is restricted on newer Android; use inexact
  alarms/notification scheduling and say "around" the time, honestly.

### Transfer rules
- Manual anytime (card action) or via low-usage policy (§2).
- New owner receives: task text, history summary (znode-written from card
  events + last owner reply, capped length), proof files list (files
  themselves only if the user taps forward, §9).
- Old owner optionally gets a one-line "task #id transferred to javri"
  note in their team session ❓ (costs tokens; proposed default: no,
  unless task was already sent to them — then yes, so they don't keep
  working on it).
- History keeps full chain: created → sent to furi → blocked → transferred
  to javri → done, with times.

### Multiple tasks per agent
- Per-agent task queue (§10): one active task delivery at a time per
  agent; others `queued` in chosen order (drag to reorder, cancel).
- Sending a second task while first is `working`: allowed, but znode
  warns "javri already has 1 active task" — agent context is one session,
  parallel tasks can confuse replies; envelope ids keep extraction sane.
  Proposed default: queue, send next when previous done/blocked, with
  "send anyway" override. ❓

## 4. Usage rings/chart
✅ Approved as designed. Rail ring + used %; long-press details + 7-day
chart from znode snapshots; cached + timestamp; unknown = `--%`;
Settings toggle. Only open item: low-usage threshold (§13).

## 5. Team changes — edge cases

- **Add member:** lazy session setup on their first team message; charter
  includes roster + short summary of team so far. Summary source ❓:
  znode-written from room history (free, mechanical, may miss nuance) vs
  ask an existing member to summarize (tokens, better). Proposed: znode
  digest of pinned tasks + last N messages, capped; the user can edit
  before sending. New member's usage/policy row created with defaults.
- **Remove member:** znode stops sending immediately; queued deliveries
  to them are cancelled (shown in room); their session, tasks they own
  (offer transfer first if active tasks exist), and past room messages
  remain. Their usage ring/policy row for this team is removed; global
  usage cache untouched.
- **Rejoin:** treated as add, but if znode still has their saved session
  link, offer "reuse old session" (context intact) vs fresh session.
- **Rename team:** znode-side rename always works. Session rename in each
  account attempted only if probe (§1) proves rename works; failures are
  listed per member ("furi's session still named Agency") — identity is
  by saved link, so a stale session name breaks nothing (§12).
- **Delete team:** confirm dialog listing consequences: room history,
  tasks, drafts, policies deleted in znode; agent sessions remain in
  their accounts (delete manually there if wanted); downloaded files in
  Downloads/znode remain. Optional "export transcript first" (§11).
  If a round is running: block deletion until round ends or the user
  cancels the round first — never delete state under a live round.
- **Team with 1 member:** allowed (acts like a named workspace); Ask =
  that member; Relay degenerates to single reply; UI hides mode picker
  noise. Removing down to 0 members = prompt to delete team instead.
- **Reset session (one member):** new session created (lazy, next message),
  old link archived in team options ("previous session, reset 21 Dec").
  Carryover: charter + summary (same source question as add-member).
  Cost: one charter+summary message to that member; other members
  unaffected and not notified unless the user sends a note. Reset is the
  fix for polluted/overlong context; it does not delete the old session.
- **Agent removed from znode entirely (slot reset):** teams containing
  them show member as "disconnected"; rounds skip with honest note or ask,
  per policy; re-adding the slot does not auto-restore team sessions
  (new login = new account until proven same).

## 6. Lazy vs immediate session setup

**Immediate:** at team creation, znode opens every member slot, creates
session, sends charter.
- Pros: team is ready instantly; setup failures surface immediately;
  first real message is fast.
- Cons: charter message spends tokens in every member account even if the
  team is never used; creating several teams = several charters each;
  setup takes minutes of slot-switching while the user waits.

**Lazy ✅ (the user's preference):** team creation is instant and free —
just name, members, roles, policies in znode. Sessions are created on
the first team message that actually includes that member.
- Pros: zero token cost for unused teams/members; creation is instant;
  @Mention-only members may never need setup until mentioned.
- Cons: first message is slower (setup sequence per member); setup
  failure appears mid-first-round instead of at creation.

### Lazy first-message sequence (per included member)
Room shows setup checklist live: `furi: opening slot → creating session
"Agency" → sending charter → verifying → sending your message`.
Charter + first message can be one envelope (charter header + message)
to save a round-trip and tokens ❓ (proposed: combined, agent replies to
the message; charter part needs no separate reply).
**Partial failure:** e.g. javri set up + replied, furi setup failed
(login expired / create control not found). Round completes for javri;
furi's status = `setup failed: <reason>` with Retry / Open slot actions;
message stays queued for furi only — retry sends to furi alone, never
re-sends to javri. Team options show per-member session state:
not set up / ready (link saved) / failed (reason, retry).

## 7. Mid-round interruption — problems and handling

Reality of the platform (RESEARCH.md + Android facts): 6 slots = 6
processes, each with its own WebView data dir; WebViews are heavy, the
system/OEM may kill background slot processes or renderers under memory
pressure; Android 12+ restricts starting foreground services from
background, Android 14+ requires declared service types, and Android 15
caps `dataSync` foreground services at 6h/24h (reset by user interaction)
— plenty for a round, but keep-alive never guarantees survival.

### Failure cases and handling
- **Screen lock / app backgrounded:** slot WebViews may pause; JS timers
  throttle; reply streaming continues server-side in the Muse account,
  but znode may not observe completion until foregrounded. Handling:
  optional foreground service during an active round only (started from
  the user's tap, with progress notification + Cancel), which greatly
  improves survival; on return, znode re-checks each waiting member's
  session page for a completed reply before declaring anything.
- **Switching slots manually mid-round:** manual 1-1 use has priority
  (§10); team delivery to that slot pauses (`paused: you're using this
  slot`), resumes when he leaves or taps resume. Never inject into a
  slot he is actively typing in.
- **App killed / phone reboot / OEM battery killer:** in-memory round
  state is gone. Handling: **round state persisted to disk at every
  transition** (round id, mode, per-member state machine:
  queued→sending→sent→waiting→replied/blocked/failed/unknown, envelope
  id, timestamps). On next launch, unfinished rounds are restored and
  shown as interrupted, with per-member resume checks (below). Suggest
  (once, in settings) exempting znode from battery optimization; never
  nag repeatedly.
- **Slot process / WebView renderer killed:** renderer-gone callback must
  be handled (destroy dead WebView, recreate, reload saved session link);
  unhandled, it can kill the host process. Member state becomes
  `unknown — checking` until the session page reloads and znode looks
  for its envelope + reply.
- **Network loss mid-send:** the dangerous ambiguity — did the message
  reach Muse? Handling: state `unknown`, and on reconnect znode checks
  the session page for its envelope marker text. Found → `sent/waiting`,
  extract reply if present. Not found → offer Resend (manual tap).
  **Never auto-resend an unknown**: duplicate team messages pollute the
  session and waste tokens. Idempotency: every envelope carries round id
  + member id; extraction only accepts a reply after that envelope.
- **Login expired in a slot:** member `blocked: login needed`, tap opens
  slot; round continues for others (Ask) or pauses (Relay, with skip).
- **Muse page changed / extraction fails:** member `failed to read reply`
  + diagnostics + Open slot; reply may exist in session — znode says so
  instead of claiming no reply.

### Resume protocol (on app return / round reopen)
1. Load persisted round state. 2. For each non-final member, open/check
session (respecting 1-1 priority), search for envelope id. 3. Classify:
reply present → extract, `replied`; envelope present, no reply yet →
`waiting` (resume watching); envelope absent → `not sent`, offer send;
cannot verify → stays `unknown` with reason. 4. Room shows a resume
summary line. No step sends anything without the user's tap, except
continuing to watch an already-sent member.

## 8. Long work + role routing (designer / tester / researcher)

the user's scenario: team of 3 with roles; he writes in group "make the
website text bigger" — do all reply, or must he @mention the designer?
He prefers agents give replies and feedback.

### Routing options
1. **Ask all:** everyone replies. Best feedback, highest token cost,
   noisy for a one-role job (researcher has nothing to do).
2. **@Mention explicit:** only designer acts. Cheapest, precise, but
   the user must always know who owns what; no feedback unless he also
   mentions tester.
3. **Role-based suggestion (recommended default):** znode reads member
   roles + message keywords locally (simple matching, no AI call, no
   tokens) and pre-selects likely owner(s) in the composer:
   "Send to: [designer ✓] [tester] [researcher] — Ask all" as tappable
   chips. One tap to adjust; nothing sends to unselected members.
   Unselected members are **silent watchers**: they receive nothing now,
   but a one-line digest is included in their next envelope so context
   is not lost.
4. **Manager routing:** a designated manager agent receives the message,
   decides owner, znode relays. Most "team-like", but costs manager
   tokens every message, adds latency and a failure point. Later phase.
5. **Do + verify loop:** owner does the work, then znode offers (or task
   preset includes) "send result to tester for feedback" — tester reply
   posts in room; designer gets tester feedback only if the user taps
   "send feedback to designer". Feedback without triple cost.

**Recommended default:** role-suggestion chips + silent watchers + digest,
with Ask all one tap away. For "make the website text bigger": designer
pre-selected; the user can tick tester for feedback; researcher stays
silent but informed later. If roles/keywords match nobody, default to
Ask all for small teams (≤3) and ask-to-pick for larger ❓.

### Progress / feedback during long work
- Charter instructs status-line replies for tasks/rounds (started /
  working: … / blocked: … / done: …). Each extracted status updates the
  room card in place (one evolving status line per member, not a spam of
  bubbles); final reply posts as a normal bubble.
- Honesty: znode only shows statuses the agent actually sent or page
  states it observed (streaming, approval card). Between updates it shows
  "working… last update 4 min ago", never invented percentages.
- "Check again" button re-reads the session for newer status/reply;
  optional auto-check interval while round screen is open ❓ (battery).
- Feedback request shortcut on any agent reply: "Ask tester to review"
  sends reply + context to chosen member (§8.5).

## 9. Files between agents — storage options

**(a) Local: Downloads/znode + per-team folder ✅ recommended phase 1**
- Already the v17 design: MediaStore into `Downloads/znode` on API 29+
  needs no storage permission for files znode itself creates (scoped
  storage); app-specific dirs need none either. Per-team subfolder
  `Downloads/znode/<Team>/` keeps files findable; optional SAF folder
  picker if the user wants a custom location (persisted grant, one-time).
- Relay: agent file → download to team folder → the user taps
  "Forward to furi" → upload into furi's team session. ✅ Manual tap per
  file is the default (privacy + token control, decided 2026-12-21);
  per-team auto-forward option also available, off by default, announced
  in-room when it fires.
- Cost $0, works offline, private (files stay on phone; Downloads is
  visible to other apps with media/file access — note honestly; app-private
  storage option for sensitive files ❓). Size limit = phone storage;
  v17 blob cap 100 MB noted. Weakness: phone is single point of failure;
  agents cannot fetch files themselves while app is closed.

**(b) One Google Drive**
- znode could upload to the user's Drive via Drive API (`drive.file`
  scope = only files the app creates/opens; needs Google Cloud project,
  OAuth consent, sign-in in app — Google sign-in is blocked inside
  WebViews, so native sign-in flow required).
- Core problem: agents live in separate Muse accounts. A Drive file is
  invisible to furi unless furi's Muse account has Drive connected and
  permission to that file, or znode pastes a share link into the session
  (anyone-with-link = privacy risk; agent fetching links is unreliable).
  So Drive does not remove the download→upload relay; it only adds a
  cloud copy. Setup cost high, benefit low for phase 1.
- Verdict: not recommended now. Revisit only if the user wants cloud
  backup of team files for himself.

**(c) Supabase free storage (phase 2 bridge)**
- 1 GB storage / 5 GB egress free (RESEARCH.md), shared bucket agents can
  reach via bridge scripts even when phone app is closed. Real
  agent-to-agent file sharing. Costs: setup per account, security design
  (never open anon policies, no secrets in room), free project pauses
  after ~1 week inactivity. Verdict: phase 2, with bridge room decision.

**(d) Direct relay only (no kept copy)**
- Download → upload → delete local copy. Saves space, loses audit trail
  and re-forward ability. Offer as per-team toggle "keep team files"
  on/off; default keep.

**Recommendation:** (a) local team folders + manual forward now;
(d) toggle; (c) later with bridge; skip (b).

## 10. Per-agent queue (team messages only)

- ✅ Queue applies to team deliveries/tasks only. Manual 1-1 chat is
  never queued, blocked, or injected into.
- One active team delivery per agent at a time across all teams
  (two teams messaging javri: second waits). FIFO by default.
- **1-1 priority:** if the user is actively in that slot (screen open /
  recent typing), team delivery to that agent pauses with visible state
  `waiting: you're using javri`; resumes when he leaves the slot or taps
  "send now anyway" (still never while composer has his unsent text —
  wait or warn ❓ proposed: warn + confirm).
- Queue visibility: team room header chip "2 queued for javri" and agent
  profile shows queue list; each item: team, mode, age, Cancel, and
  drag-reorder within that agent's queue. Cancelling a queued item never
  affects already-sent members of its round (round shows that member
  `cancelled`).
- Queue persists across app kill (§7 state persistence); on relaunch,
  queued items stay queued until the user resumes — no surprise sends
  after reboot.

## 11. Notifications

- ✅ Types: round finished (summary: 2 replied, 1 blocked), member
  blocked/approval needed, task done, task blocked, task due reminder,
  setup failed (first-message lazy setup), download finished (existing).
- Tap action opens the exact place: team room / task card / blocked
  member's slot. Action buttons where safe: "Open slot" (blocked),
  "View" (done). No approve-from-notification (approvals happen in the
  Muse page, by the user, deliberately).
- Permission: Android 13+ notification runtime permission requested in
  context (first round/task), with honest explanation; if denied, in-app
  badges only, no repeated nagging.
- Grouping: one notification per team round, updated in place as members
  finish (not one buzz per agent); blocked/approval may break through
  immediately ❓ (proposed: yes, it's the one needing him).
- Quiet options: per-team mute, global "only blocked + done", do-not-
  disturb respected by system. Foreground-service progress notification
  during active round (§7) doubles as the round status; it is separate
  from completion alerts and can be collapsed by Android.
- History/export (carried over): team room searchable; export transcript
  as text file to Downloads/znode ❓.

## 12. Session naming and collision

- ✅ Session name = team name exactly (`Agency`).
- Collision risk: the user may already have a session named `Agency`, or
  two teams could share a name in different member sets. znode therefore
  **never identifies a session by name**: identity = saved link/id from
  setup, verified before send (§1). Name is only a human label.
- If rename succeeds but a same-name session exists, nothing breaks;
  team options show "session: Agency (linked)" with Open button so he
  can see which one it is. If he manually renames/deletes the linked
  session in Muse, verification fails honestly → `session lost — re-link
  or reset` (§5), never a silent switch to the name twin.
- Duplicate team names in znode: allow but warn at creation ("you already
  have a team named Agency") ❓ proposed: allow, since sessions are
  per-account and links disambiguate.

## 13. Still open — questions for the user (with proposed defaults)

1. Manual chat inside a team session: allowed as team context?
   Proposed: **yes** — znode only extracts replies to its own envelopes.
2. Low-usage threshold: proposed **used ≥80%** warns; ≥95% stronger
   warning. Per-team adjustable.
3. Pre-set "transfer to X when low" policy: keep (with §2 safeguards)
   or stricter ask/skip only? Proposed: **keep with safeguards**.
4. Build order: proposed **(1) usage rings/chart, (2) session probe +
   dedicated sessions + Ask/@Mention, (3) Relay/digest/tasks/policy,
   (4) roles/manager/debate**. Probe (§1) could jump first since
   everything depends on it.
5. Charter + first message combined in one envelope? Proposed: **yes**.
6. Role-suggestion routing as composer default (§8)? Proposed: **yes**,
   Ask all one tap away.
7. Task queue: send next task only after previous done/blocked?
   Proposed: **yes, with "send anyway" override**.
8. Old owner notified on task transfer? Proposed: **only if already sent**.
9. ✅ Decided 2026-12-21: manual tap default, auto-forward as per-team
   option (off by default).
10. Blocked/approval notification breaks through immediately?
    Proposed: **yes**; other alerts grouped/quiet.

## 14. First test team: "znodeTest" (the user's plan, 2026-12-21)

Members: the user + javri + furi. Purpose: prove the whole flow on the
only two connected accounts before real teams.
- Do NOT send test messages with the current v17 engine expecting
  dedicated sessions — it types into whatever session is open (pollutes
  1-1). Creating the team shell is harmless; first real send waits for
  the session-probe build.
- Test sequence once probe build exists:
  1. Create team "znodeTest" (javri + furi) — lazy, nothing sent.
  2. First message Ask team: "introduce yourselves in one line" —
     watch per-member setup checklist, charter+message combined.
  3. Verify in each slot: session named "znodeTest" exists, 1-1 clean.
  4. @mention one agent only; other stays silent, gets digest next time.
  5. Relay one round; check second agent saw first reply.
  6. Task dedicated to one agent; transfer it to the other.
  7. Interrupt a round (lock phone / switch slot); check honest resume,
     no duplicate.
  8. File from one agent → Downloads/znode/znodeTest → forward tap to
     the other.
  9. Usage rings + long-press chart check against Muse's own numbers.
- Evidence per step: screenshot + diagnostics lines for that feature.
