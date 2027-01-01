# SlopBuddy: the contract

This file is the living contract for SlopBuddy. Read it before changing
anything. A change that goes against a decision starts as a new or amended
decision here (with the date and the reason), in the same change as the
code. Code comments cite decisions by number.

## Mission

A native Android app for the agents and models you run yourself. It is
calm, legible and trustworthy enough for someone who has never seen a
terminal, and it has depth for people who have. It is not a terminal skin,
not a meme app, and not a cloud service: SlopBuddy talks only to the
servers you point it at.

## Module map

| Module | What it is |
|---|---|
| `protocol/` | Pure Kotlin JVM. Address policy, HTTP plumbing (`Wire`), SSE reader; `agent/` holds the interface and types every agent shares (43), `hermes/` the Hermes models, events, client and its `HermesAgent` mapping, `odysseus/` the same for Odysseus; `openai/` holds the OpenAI-compatible client, models and `ThinkTags`. No Android imports, so it is tested on the plain JVM. |
| `app/` | Compose UI, the run hub, storage and security. |
| `app/.../agents/` | `AgentHub` (owns live runs), `Turns` (transcript shape and the live-turn reducer). |
| `app/.../chats/` | `ChatHub` (owns answers being written, titles). |
| `app/.../notify/` | `NotifyRules` (pure), `NotifyWatcher`, `Notifier`, `WorkService`, `ApprovalReceiver`. |
| `app/.../data/` | `JsonFile` (atomic JSON files), `AgentStore` (agents.json), `ServerStore` (chat-servers.json), `chat/` (Room `ChatDb`, `ChatStore`, `PhotoWindow`), `Prefs`, `LocalNetwork`. |
| `app/.../share/` | Share drafts (`DraftStore`, `ShareIntents`), photo preparation (`PhotoPrep`), message-box photos (`Attachments`). |
| `app/.../backup/` | Encrypted backups: file format (`BackupCrypto`), `Backups` (write, preview, restore), `AutoBackup` (daily to a folder), `Passphrase`. |
| `app/.../security/` | `SecretBox` (Keystore AES-GCM), `confirmIdentity` (Android's own fingerprint or screen-lock prompt). |
| `app/.../ui/` | Root and navigation, theme, home with the space switch, agents, chats, markdown, settings. |
| `baselineprofile/` | Baseline Profile generator (startup, space switch, session list). |
| `docker/`, `Makefile` | The only supported build (decision 5). |

## Decisions

1. **Name, license, tone (2026-12-11).** SlopBuddy, AGPL-3.0-or-later from
   the first commit. The mascot is Sir SlopALot (decision 17). Wording is
   plain American English, no jargon in the main path, no em dashes.

2. **Two backends, two spaces (2026-12-11).** Agents (Hermes Agent first,
   later Odysseus and similar) do work over time: steps, approvals, runs
   that outlive the screen. Chats (any OpenAI-compatible endpoint, with
   Converge first-class, native Anthropic later) are conversations. They
   are different enough to get different screens, not one screen with
   flags. See decision 11 for how they look.

3. **Latest Android only (2026-12-11).** minSdk = targetSdk = 37
   (Android 17). We use new platform features where they help (local
   network permission, predictive back, edge to edge) without compat
   shims. Raising the floor needs no discussion; lowering it does.

4. **No Google services, no telemetry (2026-12-11).** No Firebase, no Play
   Services, no analytics, no crash reporting. Works on GrapheneOS
   without sandboxed Play. Release builds strip `android.util.Log` (R8
   `-assumenosideeffects`), so a release log never holds a prompt or a
   key.

5. **Containerized build (2026-12-11).** Docker + Makefile is the only
   supported build; CI runs the same Gradle tasks. Toolchain pins live in
   `docker/Dockerfile` and `gradle/libs.versions.toml`; the Gradle wrapper
   is SHA-pinned. Same stack as Ballista and CDRack: Kotlin 2.5, AGP 9.5,
   Compose BOM 2026.12, JDK 21, Gradle 9.8.

6. **No DI framework; a pure protocol module (2026-12-11).** `AppGraph`
   in the Application builds the long-lived objects once. Everything that
   speaks a wire format lives in `:protocol`, free of Android, so it is
   tested fast and could serve another client.

7. **Hermes through its native API (2026-12-11).** Sessions live on the
   server (`/api/sessions`); SlopBuddy keeps no copy of transcripts. Work
   goes through `/v1/runs` (start with an `Idempotency-Key`, follow
   `/v1/runs/{id}/events` over SSE, resume with `Last-Event-ID`), because
   a run there survives the phone dropping the connection. The
   `/api/sessions/{id}/chat/stream` shortcut is not used: it interrupts
   the run on disconnect. Profiles map to the `/p/<profile>` prefix. An
   agent is refused at connect time when `auth.required` is false or a
   required feature (run_submission, run_events_sse, run_stop,
   run_approval_response, session_resources) is missing.

8. **Keys never leave the phone in the clear (2026-12-11).** API keys are
   sealed with AES-256-GCM under a non-exportable Android Keystore key:
   StrongBox when present, TEE otherwise, `setUnlockedDeviceRequired`,
   with the agent id as associated data. `agents.json` lives in
   `noBackupFilesDir`; `allowBackup=false` and the data extraction rules
   exclude everything, so neither cloud backup nor device transfer copies
   it. If the Keystore key is gone the agent asks for its key again;
   nothing falls back to plaintext. `toString` of every type holding a key
   hides it. Amended 2026-12-13 (decision 39): keys leave the phone only
   inside a backup you make, encrypted under your passphrase, after your
   fingerprint or screen lock.

9. **Address policy (2026-12-11).** `https://` always works. Plain
   `http://` only to local or VPN addresses: RFC 1918, loopback,
   link-local, 100.64.0.0/10 (Tailscale, NetBird), fc00::/7, and the
   `.local`, `.lan`, `.home.arpa`, `.internal` suffixes. Checked twice:
   by `AddressPolicy` on the typed address, and by the `CleartextGuard`
   network interceptor on the socket address actually connected, so DNS
   cannot turn a local name into a public one. No credentials, query or
   fragment in the address. Redirects are never followed (a redirect
   could carry the key elsewhere). Trust is the system CA store only; no
   user CAs, no "accept any certificate". The network security config
   permits cleartext at the platform level because the app enforces the
   stricter rule itself.

10. **Permissions (2026-12-11).** `INTERNET`, `ACCESS_NETWORK_STATE`
    (granted at install; the network callback of decision 15 needs it, and
    without it the app crashes at start) and, on Android 17,
    `ACCESS_LOCAL_NETWORK`. The latter is asked for only when the agent's
    host resolves to a local address, at the moment of connecting, with
    the reason on screen. M3 adds `POST_NOTIFICATIONS` (asked once, the
    first time you send work), `FOREGROUND_SERVICE` and
    `FOREGROUND_SERVICE_SPECIAL_USE` (decision 28). No storage, contacts or
    location: photos come through the photo picker or a share, which grant
    the chosen items only (37). Decision 39 adds `USE_BIOMETRIC` (amended
    2026-12-13: it was missing, so the prompt before a backup with keys
    would fail on a phone; lint found it, tests fake the prompt): a normal
    permission granted at install that lets the app show Android's own
    fingerprint or screen-lock prompt and learn only yes or no. It is not
    an app lock.

11. **Two spaces, told apart without words (2026-12-11).** Agents are
    squircles and warm brass; Chats are circles, pills and cool slate.
    Portraits, cards, inputs, the switch indicator and the accent all
    follow the space. The floating switch at the bottom morphs shape and
    color as it slides, with a segment-tick haptic. The last space is
    remembered.

12. **Own palette and type, light and dark (2026-12-11).** Warm paper by
    day, soft ink by night, following the system unless set in Settings.
    No Material You: the look is the app's own and stays stable.
    Attention is terracotta, used only when the agent needs you. Figtree
    (humanist sans) for everything you read, Fraunces (soft serif) for
    titles and names, both bundled, OFL. Monospace only inside code
    blocks and commands, never as decoration.

13. **Motion (2026-12-11).** Springs without bounce; nothing loops unless
    it means something. The only idle animation is the breathing ring
    around a portrait while its agent works, read in the draw phase so it
    never recomposes. With animations off in system settings it is a
    still ring. Shared bounds carry the portrait from card to header.

14. **Transcript shape (2026-12-11).** Your turns are soft blocks on the
    right. Agent turns are not bubbles: they are prose on the page, led by
    the agent's portrait and name, with tool work folded into one quiet
    "Steps" row that reads as a sentence ("Ran 2 commands and searched
    the web") and opens to each step with its detail and result. Thinking
    is folded the same way. Saved and live turns use the same parts, so a
    finished run does not jump when it is saved.

15. **The hub owns runs (2026-12-11).** `AgentHub` holds every live run
    for the whole process, not the screen. Screens observe it. It
    reconnects with backoff (1 s to 30 s, cut short when the network comes
    back), resumes from the last sequence number, retries a start once
    with the same idempotency key, and writes active run ids to
    `active-runs.json` so they are picked up again after process death
    (replayed from the start, reduced to the same state). A run that ends
    clears itself when its session is reloaded. Amended 2026-12-23: the
    hub also does the sending, so leaving right after Send loses nothing;
    a session has one run at a time; a stop that fails puts the run back
    where it stood; a locked phone delays a reconnect, it never fails the
    run.

16. **Navigation 3 (2026-12-11).** The back stack is plain state: typed
    keys, predictive back, per-entry ViewModels and saved state through
    the entry decorators. No string routes.

17. **The mascot is used sparingly (2026-12-11).** Sir SlopALot is the
    app icon (a helmet with a terracotta plume), the empty state, and the
    default name suggestion for a new agent. Not on every screen, never
    in error messages, never a joke at the user's expense.

18. **Markdown is shown, never executed (2026-12-11).** Parsed with
    commonmark (GFM tables and strikethrough) on a background thread and
    drawn with our own composables. Raw HTML is shown as text. Images are
    never loaded (a remote image is a tracking pixel and a data leak);
    they become a link with their alt text. Every link opens behind a
    confirm dialog that shows the real host. Amended 2026-12-23: the
    address shown is the one opened, and nesting is capped at 32 levels.

19. **Approvals (2026-12-11).** An approval request opens a full sheet the
    moment it arrives: what the agent wants in its own words, the exact
    command (as Hermes redacted it), and the choices it offered. "Allow
    once" is the easy, primary choice; "Allow for this session" is
    secondary; "Don't allow" is outlined in terracotta; "Always allow
    this" is a quiet text button behind its own confirm dialog. A long
    command wraps and scrolls, so all of it can be read and every answer
    stays on screen (2026-12-23). The agent
    portrait carries a terracotta ring and dot until you answer, on every
    screen.

20. **Chat servers are declared (2026-12-11).** You say what a server is,
    Converge or OpenAI-compatible; SlopBuddy never guesses it from the
    address or the answers. The API address is entered as the server
    documents it, `/v1` included, and used as given; on a 404 the add
    screen only suggests adding `/v1`. The key is optional and sealed as
    in decision 8, with the server id as associated data. Servers live in
    `chat-servers.json` in `noBackupFilesDir`. The address policy (9), the
    no-redirect rule and the local network permission (10) apply as for
    agents. A server is saved only after its model list loads with the
    key. Removing a server erases its key and drops its client from
    memory; its chats stay readable and can move to another model.

21. **Chat history in Room, on the phone (2026-12-11).** Unlike Hermes
    sessions, OpenAI chats have no server-side history, so SlopBuddy keeps
    them: `chats.db` (Room) in `noBackupFilesDir`, never backed up (8).
    Chosen with the owner: protected by Android's file-based encryption,
    no extra database cipher (no SQLCipher; the phone's encryption and
    the unlocked-device rule are the boundary). Search is SQL `LIKE` over
    titles and message text with `\` escaping, so `%` and `_` are
    literal; no FTS until it is needed. Schemas are exported to
    `app/schemas/`; a version bump needs a written migration, never a
    destructive fallback. Amended 2026-12-13: still no automatic Android
    backup; the only way chats leave is an encrypted backup you make (39).

22. **The chat hub owns answers (2026-12-11).** `ChatHub` writes every
    answer for the whole process, like `AgentHub` (15), so leaving a chat
    never cuts it off. Your message is saved before the request goes out.
    Stop keeps the answer as far as it got (STOPPED, still sent back as
    context); a failure is saved (FAILED) with its reason but never sent
    back. An OpenAI stream can't be resumed: if Android ends the app
    mid-answer that answer is lost and can be asked for again (27). One
    answer at a time per chat; the live reply gives way to its saved copy
    only once that copy is on screen, so nothing jumps. Amended
    2026-12-23: the hub also saves and sends, one exchange at a time, so
    neither leaving nor a double tap loses or repeats a message.

23. **Chats look like chats (2026-12-11).** Decision 11 applied: round
    model portraits (initial and color from the model's name), round
    bubbles for your messages, pill inputs and chips, slate accent.
    Answers are text on the page led by the model's portrait, as in
    decision 14. One list of all chats, newest first, whatever server or
    model; each chat remembers its server and model. The model chip
    under the title switches the model for the rest of the chat. A new
    chat starts with the model used last.

24. **Reasoning folds (2026-12-11).** Reasoning comes from
    `reasoning_content`, `reasoning`, or a leading `<think>` block in the
    text, and is shown folded as "Thinking" like agent thinking (14). It
    is saved with the answer but never sent back to the model.

25. **Context meter (2026-12-11).** A thin ring in the chat's top bar:
    tokens of the last answer (`usage`, asked for with
    `stream_options.include_usage`) against the model's `context_length`
    from `/v1/models`. Shown only when both are known; never estimated.
    From 85% it turns terracotta and a line above the input says older
    messages may be forgotten. Switching model resets it.

26. **Chats name themselves (2026-12-11).** Until then the title is the
    first line of your first message. After the first answer, the same
    model gets one short, non-streaming request for a title (reasoning,
    quotes and markdown stripped, 60 characters at most). If that fails
    the first line stays. Your own rename always wins and is never
    overwritten.

27. **Regenerate and edit, last exchange only (2026-12-11).** "Answer
    again" drops the last answer and asks again; "Edit" replaces your last
    message and drops what followed. Older versions are discarded, not
    branched. Both are one transaction in `ChatStore`.

28. **Away from the app: a service only while work runs (2026-12-11).**
    Hermes has no push and the phone has no Google services, so chosen
    with the owner: while an agent run or a chat answer is in progress,
    `WorkService` (type `specialUse`; SlopBuddy is not on Play, and
    `dataSync` has a daily time cap) keeps the process and the hubs' live
    connections alive behind a minimal ongoing notification, and stops
    itself when nothing is in progress. It owns no work; the hubs do (15,
    22). No polling, no wake-ups when idle. Android only lets it start
    while the app is in front, so a run restored after process death in
    the background is followed without it until the app is opened.
    `NotifyRules` (pure, tested) tells each event once: an agent needs you
    (high importance), an agent finished, failed or stopped, a chat answer
    is done or failed (both low importance). Nothing is posted while a
    SlopBuddy screen is visible; a question still waiting when you leave
    is posted then. Every notification is `VISIBILITY_PRIVATE` with a
    public version that names nothing ("An agent needs you"). A tap opens
    the session or chat; tap extras only pick a screen and never act.
    Notifications are asked for once, when you first send work; Settings
    links to Android's notification settings.

29. **Answering approvals from a notification (2026-12-11).** Chosen with
    the owner: "Allow once" and "Don't allow" only, each with
    `setAuthenticationRequired`, so Android asks for unlock first. "For
    this session" and "Always" stay in the app (19). The notification
    shows the agent's own description, never the command. Buttons go
    through a non-exported receiver with an immutable PendingIntent, and
    only when the request has a `request_id`: `approveRequest` answers
    only if that exact request is still the one waiting, so a stale
    notification can never answer a newer question. After the app was
    ended the receiver waits up to 5 s for that question to come back
    (2026-12-23). If sending fails the
    notification says so and opens the session.

30. **True black (2026-12-11).** Asked for by the owner for OLED screens:
    an optional switch in Settings that swaps the ink palette for
    `BlackPalette` whenever the theme is dark, also when it follows the
    phone, so day stays paper. Everything behind content (background,
    surfaces, sheets, space tints) is #000; what you touch (cards, inputs,
    bubbles, the space switch) keeps a near-black warm grey #151412 with a
    firmer outline, so it still has edges. Text is slightly dimmer than
    ink (full white smears on OLED), the soft accent fills are darker so
    they don't glow, and brass and slate stay as bright as in ink. The
    chat screens now sit inside the Chats space theme, so their accent is
    slate as decision 11 always said (in M2 they wrongly showed brass).

31. **Conversations stay in view (2026-12-11).** Sessions and chats are
    lists in reverse layout (newest at index 0), so a growing reply stays
    anchored at the bottom. A lazy list keeps the item you look at
    anchored, so a new reply inserted below your message landed just out
    of sight; `FollowBottom` now always goes to the bottom after you send
    (as messaging apps do) and follows new items at the bottom only when
    you were at or near it, never while you read further up. A session
    screen is never blank: it shows a loading mark, or the error with
    "Try again", and refreshes on return when its transcript is older than
    30 s or failed, keeping what is shown if that fails. Idle pooled
    connections are dropped when the network changes and after a minute
    away, because one that died while the phone slept made the first
    request hang for its timeout.

32. **Notifications carry the reply (2026-12-11).** Owner feedback: "Sir
    SlopALot finished" alone said too little. Like a messaging app, the
    finished notification now shows the agent's last reply (markdown made
    plain, expandable, about 1000 characters at most), a failure shows its
    reason, and a chat answer shows the answer. Approvals still show only
    the description, never the command (29). Correction to 28: a private
    notification's full content does show on the lock screen unless the
    phone's own "sensitive notifications" setting hides it; the public
    version (which names nothing) is what Android shows when it does.
    SlopBuddy follows that setting, as other apps do. Hermes cannot push
    to an API client (its API server's `send()` is a stub,
    `supports_async_delivery = False`), so only runs SlopBuddy starts or
    follows can notify; jobs Hermes runs on its own deliver elsewhere.

33. **A model per Hermes session (2026-12-11).** Owner request. A chip
    under the session title shows the model ("Default · qwen3-30b-a3b",
    or the one you picked, in brass) and opens a searchable sheet of the
    agent's models from `GET /api/model/options?include_unconfigured=false`,
    grouped by provider in Hermes's order, with "Agent default" first.
    Hermes's `/v1/runs` reads `model` and `provider` from each run's body
    and ignores a session's saved model, so SlopBuddy keeps the pick per
    session on the phone (`session-models.json`, ids only, removed with
    the agent) and sends it with every run. It is also saved on the server
    with `POST /api/sessions/{id}/model`, best effort, so Hermes's own apps
    show the same choice; "Agent default" saves the agent's default
    there. A pick made before the first message goes to the new session.
    The chip is disabled while a run is in progress; a choice applies from
    the next message. The agent's own default is never changed from the
    app (Hermes has no API for its config). Amended the same day after the owner
    saw Nous Portal's catalog (about 40 models, not logged in) bury their
    own: the sheet lists the current provider first, then providers the
    agent's config declares (`is_user_defined`), then catalogs. To remove a
    provider for good, set `model_catalog.excluded_providers` in Hermes's
    `config.yaml`; SlopBuddy keeps no hide list of its own.

34. **Scheduled jobs, read and steered, not written (2026-12-11).** Owner
    request. A "Scheduled" card on the agent page ("2 of 3 active · next
    in 5 h") opens a list of the agent's jobs from
    `GET /api/jobs?include_disabled=true`: name (or the prompt's first
    line), the schedule in words where the cron pattern is common (else as
    Hermes wrote it), next and last run, a status pill (running,
    scheduled, paused, failed, done) with the last error, and on tap the
    prompt and where results go. Actions: Run now, Pause or Resume, and
    Delete behind a confirm that offers pausing instead. Jobs are made and
    changed by asking the agent in a session, as Hermes intends, so there
    is no editor. A job's output can't be shown: Hermes keeps it on the
    server or delivers it to another platform (32), and the list says so
    plainly. A server without the cron module (501) or an older Hermes
    (404) hides the card. The list refreshes on return and every 10 s
    while a job runs.

35. **A new session stays itself (2026-12-11).** Owner report, twice: a
    session started with "New session" went to the empty "What should ...
    do?" page after a run, though nothing was lost (reopening it showed
    everything). Cause: the screen chose the empty page from the id it was
    opened with, which stays "none" for a new session, and the live run
    that hid this is cleared once the run is done and the transcript
    reloaded. The screen now goes by the view model's session, which the
    first message sets. `newSessionKeepsItsTranscriptAfterTheRun` (a run
    that finishes in a session started on that screen) shows the empty
    page on the old code and the reply on the new.
    Amended 2026-12-12: a race found while chasing that test failing on
    GitHub's slower runner. The hub announces a finished run once, and the
    screen learned its new session's id only after `send` returned, so a
    fast run could finish unheard: no reload, and the finished run never
    cleared. `AgentHub.send` now hands the id to the screen (`onSession`)
    right after creating the session, before the run starts. The CI
    failure itself was the test: a plain `rule.waitUntil` mostly sleeps on
    the main thread Robolectric gives the test, so the screen's reload
    stayed queued. `waitForApp` idles the main thread between checks;
    proven by a temporary 1.5 s delay on the history call, which failed
    the old wait exactly as CI did and passed the new one.

36. **Share to SlopBuddy (2026-12-13).** Owner request. SlopBuddy takes
    `SEND` of `text/plain` and `SEND`/`SEND_MULTIPLE` of `image/*`. A
    share becomes a draft (`cache/share/drafts/<id>.json`, photos
    prepared next to it, decision 37) and opens "Send to…" in the sharing
    app's task, starting this window there so a SlopBuddy open elsewhere
    keeps its place (`MainActivity` start keys, a window-local channel
    for `onNewIntent`, notification taps included since 2026-12-23). Only
    `content://` streams are read; a `file://` one could name SlopBuddy's
    own files. The screen shows
    what was shared, then per agent "New session" and its 5 latest visible
    sessions (a server that fails says so; a new session still works),
    then "New chat" and the 5 latest chats. (Chats were offered only for a
    share without photos until decision 38 gave chats photos.) Picking replaces
    "Send to…" with the agent page and the session (or the chat), and the
    draft fills that message box once (`DraftStore.take`). Nothing is ever
    sent by itself: a share comes from another app and you read it before
    it goes. A browser's title and address are both kept (title, newline,
    address) unless the text already holds the title. Drafts and photos
    older than two days are pruned at start.

37. **Photos to the agent (2026-12-13).** Owner request, with 36. An
    attach button in the session's message box opens Android's photo
    picker (no permission; only the chosen photos reach the app), up to
    Hermes's 10 per message. Each photo is decoded with `ImageDecoder`
    (orientation applied), shrunk to 2048 px on the long edge, and saved
    again as JPEG at quality 85 (lower until it fits 1.8 MB), or as PNG
    when it came as a PNG that fits. Saving again drops every metadata
    block, GPS and camera included; this is the point, not a side effect.
    The run's `input` becomes one user message of a text part (left out
    when blank) and `image_url` parts with data URLs. Photos go with a new
    message only; while a run works the button is off and steer stays
    words. A send that fails puts the photos back in the box. While the
    turn is live it shows the phone's copies; afterwards Hermes keeps the
    photo and its history only has `[Image attached at: <path>]` notes,
    so a saved turn shows a "Photo" chip (its server path never), and a
    photo sent without words matches its saved copy, to which Hermes adds
    "What do you see in this image?". Chats got photos in decision 38.

38. **Photos in chats (2026-12-13).** Owner request, chosen over a server
    of any kind (40). The chat message box gets the same attach button and
    photo preparation as decision 37 (`Attachments`, shared with the
    session screen). A chat server keeps nothing, so the phone keeps the
    photos: moved out of the cache on send into
    `noBackupFilesDir/chat-photos/<chat id>/`, with rows in the new
    `message_photos` table (schema 2, written migration 1 to 2, tested
    against the exported version 1 schema; a migration that leaves the
    index out fails the test). Every request carries the whole
    conversation, so sending every photo every time would fill the model's
    context and slow each answer: `PhotoWindow` sends a photo with the
    message it came in and your next 2, then puts
    `[The user sent a photo here earlier; it is no longer attached]` in
    its place. The model keeps what it said about the photo in its own
    answers, and the note lets it ask for the photo instead of guessing.
    The same rule drives the screen: a photo outside the window is dimmed
    and labeled "No longer sent", the newest such photo says why, and a
    tap offers "Send again", which puts a copy in the message box. Title
    requests (26) never carry images, only "[photo]". A message of photos
    alone starts a chat titled "Photo". Editing your last message (27)
    changes the words only; its photos stay. Deleting a chat deletes its
    folder, and a sweep at start removes files no row knows. Whether a
    model can read images is not guessed (20): a model that can't fails
    the answer with the server's own error, and "Answer again" can switch
    models. `ChatMessage` sends `content` as text and `image_url` parts
    only when it has photos; otherwise the plain string, as before.

39. **Encrypted backups and restore (2026-12-13).** Owner request: move
    to a new phone without a server, restore connections, chats or both.
    *Contents:* "Connections and settings" (agents and chat servers with
    their keys, models picked per session, theme and true black) and
    "Chats" (every chat with messages, thinking and photos). Hermes
    sessions are not included: they live on the Hermes server. *Format*
    (`BackupCrypto`, version 1): the passphrase becomes a 32-byte master
    key with Argon2id (64 MiB, 3 passes, 1 lane, random 16-byte salt;
    Bouncy Castle 1.86, its lightweight API only, never as a provider);
    each file gets its own AES-256 key by HKDF-SHA256 with a random
    16-byte file salt; content is AES-256-GCM in 64 KiB chunks whose nonce
    is a counter and a last-chunk flag (the STREAM construction), with the
    51-byte header as associated data of every chunk. A cut, reordered,
    extended or altered file fails to open. The header is the only plain
    part and holds no counts. Inside is a zip: `manifest.json` first (the
    preview reads only that), `config.json`, `chats.json` (JSON, so an
    older backup restores into a newer app) and `photos/<chat>/<name>`
    (names checked: no paths). Readers refuse header settings SlopBuddy
    never writes (Argon2 memory above 128 MiB), so a crafted file can't
    demand gigabytes, and check every id, address and photo name before
    anything is applied (2026-12-23: a chat id could be `..`). Weighed with
    the owner: age through kage (too young), PBKDF2 (cheap for GPUs),
    Tink (two libraries, Google's); only SlopBuddy reads this format.
    *Making one:* tick what to include; with connections, Android's own
    fingerprint or screen-lock prompt first (`confirmIdentity`), so
    someone holding the unlocked phone can't export keys in two taps;
    a passphrase of at least 12 characters, or "Suggest one": 6 words from
    the bundled EFF large wordlist with `SecureRandom` (about 77 bits);
    then Android's save dialog (no permission). SlopBuddy never stores the
    passphrase and says so. *Restoring:* pick the file, enter the
    passphrase, see what it holds (date, app version, counts), tick
    connections, chats or both. The whole file is read and checked before
    anything changes; photos wait in the cache and JSON in memory until
    the last chunk authenticates. Nothing is deleted: connections with the
    same id are replaced (keys sealed again under this phone's Keystore,
    cached clients dropped), others stay; a chat missing here is added and
    one in both keeps the copy updated last. *Automatic backups:* a
    folder you pick (Android's folder picker, persisted grant), for
    example one Syncthing or Nextcloud syncs. The passphrase is turned
    into the master key once and kept sealed in the Keystore
    (`auto-backup.json` in no-backup storage, bound to "auto-backup",
    usable only while unlocked). A backup of everything runs when you
    leave SlopBuddy and the last is a day old: no alarms, no wake-ups
    (28). Files are written as `.partial` and renamed when complete, so a
    sync tool never copies half a file; the newest 7 are kept. A new phone
    needs one file and the passphrase. Amended 2026-12-23: a backup or
    restore goes on when you leave its screen; one that fails partway
    never leaves a file that opens; a restore that stops partway says so.

40. **No SlopBuddy server; Converge stays a proxy (2026-12-13).** Chosen
    with the owner after weighing storage in Converge, a SlopBuddy sync
    server and phone-only storage. State lives where it is made: llama-swap
    and Converge keep none (Converge stores no conversation content or
    files), Hermes keeps agent sessions on its server, and chats stay on
    the phone. A conversation that must follow you everywhere is an agent
    session; anything else leaves the phone only as an encrypted file in
    storage you choose (39). A server would not lift the photo window
    (38): that limit is about the model's context, not storage. Revisit
    only if chats are really used daily on two or more devices, and then
    as end-to-end encrypted blob sync (the server stores ciphertext and
    nothing else), never as a chat server.

41. **License notices in the app and every file (2026-12-13).** Owner
    request, to match UpSlop. SlopBuddy is AGPL-3.0-or-later, Copyright
    (C) 2026 xblackbytesx. Every source file starts with an SPDX line and
    that copyright line (a test checks the Kotlin files). Settings > About
    shows the copyright, the license and that there is no warranty, with
    buttons for the source code (`Legal.SOURCE_URL`) and the Licenses
    screen. That screen repeats the full notice, opens the complete AGPL
    text, and lists every third-party component shipped in the APK with
    its license and any notice it requires: kotlinx.coroutines' NOTICE,
    Bouncy Castle's MIT text (MIT asks for it in every copy), and the EFF
    wordlist's CC BY 3.0 credit with a link and what was changed. Texts
    live in `assets/licenses/`; `AGPL-3.0.txt` is a byte copy of
    `LICENSE`, guarded by a test. A dependency added to the APK gets an
    entry in `Legal.components` in the same change, and its license text
    if it is a new one. Only licenses compatible with AGPL-3.0 may ship
    (Apache-2.0, MIT, BSD, OFL for fonts, CC BY for data, GPL-3.0, LGPL);
    anything else is a new decision first. Links SlopBuddy owns open
    directly (`openOwnLink`); links from models and agents still go
    through LinkConfirm (18).

42. **Typed secrets and failed sends (2026-12-23).** From a full review.
    Keys and passphrases being typed live in the screen's ViewModel
    (`rememberSecretState`), never in saved instance state, which Android
    writes to disk in the clear; after process death they are typed
    again. What you confirmed for a backup is kept the same way and is
    asked again if the app was ended meanwhile. A message that can't be
    sent goes back into its box with its photos, before anything typed
    since; Send is off while a message is on its way or photos are being
    prepared. Sessions and chats share one `MessageBox`. In CI only the
    release job may write to the repository.

43. **Odysseus agents, by sign-in or token (approved and built
    2027-01-01).** Owner request. Odysseus joins the Agents space
    (2) next to Hermes: its runs also outlive the screen and it also asks
    for approval. Based on its source (v1.0.4, see "Odysseus API notes");
    connecting to a live 1.0.7 confirmed by the owner the same day.
    *Shared interface:* `:protocol` gets a small agent interface (sessions,
    history, runs, answers to approvals, models, photos, jobs) with its own
    neutral types and a list of what this agent can do. `HermesClient` goes
    behind it first, with no change in behavior and all tests green, before
    any Odysseus code. Built 2027-01-01: `AgentClient` in `protocol/agent/`,
    with `HermesAgent` mapping `HermesClient` to it. `AgentAbilities`
    lists what an agent can do (steer, limited); a missing scheduler is
    `jobs() == null`. Screens ask what an
    agent can do, never which kind it is; what it can't do is hidden.
    *Declared, not guessed:* adding an agent starts with "Hermes" or
    "Odysseus" (as in 20). Agents saved before this are Hermes.
    *Two ways to connect, one client:*
    - **Sign in (full agent).** Name, password and two-step code, once. Only
      the session is kept, sealed as in 8; the password is never stored
      (typed as in 42). It lasts 7 days, then the agent asks you to sign in
      again. Gives approvals and scheduled tasks. Email, calendar, files,
      shell and MCP also need an admin account.
    - **API token (limited agent).** An `ody_` token with the `chat` scope,
      until revoked. Chat, web search, notes and research. Odysseus refuses
      approvals and scheduled tasks to a token by design, and SlopBuddy does
      not work around that. The connect screen says so first, and the agent
      carries a "Limited" label. A question waiting from the web app shows
      "Answer this in Odysseus", without buttons.

    One way at a time per agent, switchable on the agent page; with the same
    account the sessions are the same. An expired sign-in never falls back
    to a token: an agent that suddenly can't read your mail, without saying
    why, is worse than one that asks you to sign in. A token reaches every
    chat of the account that made it, and only admins can make one, so
    someone else in the household gets their own account, not your token.
    *Runs:* an approval ends the run, and the answer starts a new one. The
    hub shows both as one turn. "Allow once" is offered only when Odysseus
    offers it; otherwise "this task" and "this chat", which are wider and
    are named as such. There is no "always". The notification (29) offers
    "Allow once" only for a single exact action; for anything wider it only
    opens the session. There is no steering and a second message cancels the
    run, so Send is off while it works. Odysseus has no idempotency key: a
    send without an answer is never repeated blindly; the client first checks
    the run status and the saved history, and says so if it still can't
    tell. OkHttp may not repeat it either (a one-shot body). Opening a
    session also picks up a run or a waiting question that began in the web
    app (`AgentHub.adopt`).
    *Connecting:* `/api/auth/status` is read before anything secret is sent;
    an address that isn't an Odysseus, one too old (no `auth_enabled` in
    that answer: no approvals or run ids either), or one with sign-in turned
    off, is refused (as in 7), each with its own message. The images under
    `ghcr.io/pewdiepie-archdaemon` stopped in July 2026 and are too old; the
    project publishes under `ghcr.io/odysseus-dev` now.
    *Scheduled tasks (34):* the same card and screen, for a sign-in only.
    Times show their zone when the phone's clock differs. The last result
    (Odysseus gives its first 500 characters) is shown, and "Open results"
    goes to the session it landed in. Odysseus's 11 built-in housekeeping
    tasks sit apart under "Built in", are not counted on the agent page and
    have no Delete, as they return by themselves. A task that needs your
    permission says to allow it in Odysseus: that grants it lasting rights,
    so it is reviewed where all its settings show.
    *Backups (39):* tokens are included like Hermes keys; sign-ins are not,
    so a new phone signs in again. Removing a signed-in agent also signs it
    out on the server, best effort, and so does replacing a sign-in with a
    new one or a token. Restoring over an agent signed in on this phone with
    the same account keeps that sign-in.
    *Not included:* screens for email, notes, calendar or documents (ask the
    agent), pairing by QR code (it carries only plain http addresses), and
    changing Auto or YOLO.
    *Cost:* these are the web app's own routes, not a promised API, and they
    change quickly. The client reads loosely (unknown events ignored, every
    field optional) and names the version it was checked against.

## Security model

What we protect: the API keys of your agents, the content of your
sessions, and the actions your agent can take on your behalf.

| Threat | Answer |
|---|---|
| Lost or stolen locked phone | Keys sealed in the Keystore, usable only while unlocked (8). |
| Backup or device transfer leaking keys | No backup of anything (8). |
| Someone on the café Wi-Fi | https required off the local network; cleartext re-checked on the socket (9). |
| A malicious or compromised server redirecting the key | Redirects never followed (9). |
| A user-installed CA intercepting traffic | System CAs only (9). |
| Agent output trying to phone home | No remote images, no HTML, links confirmed with their host (18). |
| The agent doing something you did not want | Approval sheet before risky actions; "always" needs a second confirm (19). |
| Logs leaking prompts or keys | Logging stripped from release builds; key-holding types hide it in toString (4, 8). |
| An agent with auth turned off | Refused at connect time (7, 43). |
| Chat history read off the phone | Only in no-backup storage, protected by the phone's encryption; never backed up (21). |
| Notifications revealing work on the lock screen | Private visibility: content on the lock screen only if the phone's sensitive-notifications setting allows it; commands never in a notification (29, 32). |
| Approving from a notification on a stolen phone, or a stale one | Unlock required; once/deny only, and no buttons when a yes would cover more than one action (43); only the exact waiting request (29). |
| A tap deleting a scheduled job by accident | Delete needs a confirm that offers pausing instead (34). |
| Shared content sent without you seeing it | A share only fills a message box; you press Send (36). |
| Someone with your unlocked phone exporting keys | A backup with connections needs your fingerprint or screen lock first (39). |
| A backup file found or leaked | Argon2id and AES-256-GCM under your passphrase; SlopBuddy never stores it; the header holds no content or counts (39). |
| A crafted or damaged backup | Header settings bounded, ids, addresses and photo names checked, the whole file authenticated before anything changes, nothing deleted (39). |
| Photo location or camera details leaking to the server | Every photo is saved again from pixels, which drops all metadata; picked through the photo picker, so the app sees no other photos (37). |
| A removed chat server's key lingering | Key erased and client dropped; every request checks the server still exists (20). |

Not yet covered (roadmap): an app lock and FLAG_SECURE option, and
certificate pinning per agent.

## Hermes API notes (v1.0.0)

- Auth: `Authorization: Bearer <API_SERVER_KEY>`. `GET /health` is public
  (`platform: "hermes-agent"`); `GET /v1/capabilities` lists `auth` and
  `features`.
- Sessions: `GET /api/sessions?limit&offset` (`data`, `has_more`),
  `POST` (201, `{session}`), `PATCH /api/sessions/{id}` (title, pinned,
  archived, hidden, unread, end_reason only), `DELETE`,
  `GET /api/sessions/{id}/messages?order=latest&limit&tool_preview_chars`.
- Runs: `POST /v1/runs {input, session_id}` with `Idempotency-Key` (202,
  `{run_id, status, replayed}`); `GET /v1/runs/{id}`;
  `GET /v1/runs/{id}/events` (SSE, `id:` = seq, keepalive comment every
  10 s, 1000-event backlog, `Last-Event-ID` resumes, `replay.truncated`
  when the backlog no longer reaches back);
  `POST /v1/runs/{id}/approval {choice, request_id}` (409
  `approval_not_pending`); `POST /v1/runs/{id}/stop` (409
  `run_not_active`); `POST /v1/runs/{id}/steer {input}`.
- Photos (37): `input` may be `[{"role":"user","content":[{"type":"text",
  "text":...},{"type":"image_url","image_url":{"url":"data:image/jpeg;base64,..."}}]}]`.
  At most 10 images, png/jpeg/gif/webp (sniffed from the bytes), size
  capped by `gateway.max_inbound_media_bytes`. With no text Hermes adds
  "What do you see in this image?". It saves the image under its cache
  and the history row's text gains `[Image attached at: <path>]` lines.
- Models (33): `GET /api/model/options` gives `{providers: [{slug, name,
  is_current, models[], ...}], model, provider}`; `POST
  /api/sessions/{id}/model {model, provider}` saves a session's model for
  Hermes's session chat endpoints only; `/v1/runs` takes `model` and
  `provider` in its body per run.
- Jobs (34): `GET /api/jobs?include_disabled=true` (`{jobs: [...]}`: `id`,
  `name`, `prompt`, `schedule_display`, `enabled`, `state`, `next_run_at`,
  `last_run_at`, `last_status`, `last_error`, `deliver`, `repeat`,
  `live_execution`); `POST /api/jobs/{id}/pause|resume|run` (`{job}`);
  `DELETE /api/jobs/{id}` (`{ok}`); 501 when the cron module is missing.
- Events used: `message.delta`, `message.interim`, `reasoning.available`,
  `tool.started`, `tool.completed`, `approval.request`,
  `approval.responded`, `run.completed`, `run.failed`, `run.cancelled`,
  `run.interrupted`, `run.*` status, `replay.truncated`. Unknown events
  are ignored.

## Odysseus API notes (v1.0.4, for decision 43)

Read from the source on 2027-01-01 and built against `FakeOdysseus`;
only connecting has been confirmed on a real Odysseus (1.0.7) so far.

- Token: `Authorization: Bearer ody_...`. Allowed routes are listed in
  `src/api_token_capabilities.py`; anything else is 403. Sign-in:
  `POST /api/auth/login {username, password, totp_code, remember}` sets the
  `odysseus_session` cookie (7 days, not extended by use);
  `POST /api/auth/logout`. One 401 covers a wrong name, password or code.
- Check: `GET /api/auth/status` is public (`auth_enabled`);
  `GET /api/companion/info` gives version and owner, both ways.
- Sessions: `GET /api/sessions` (a plain list, all at once),
  `POST /api/session`, `PATCH` and `DELETE /api/session/{id}`, and
  `POST /api/session/{id}/archive` and `/important` (our pin). Bodies are
  form fields. `GET /api/history/{id}?limit&offset` (100 at most); tool
  steps are in each message's `metadata.tool_events`. Deleting a starred
  session is 403.
- Runs: `POST /api/chat_stream` (form: `message`, `session`, `mode=agent`,
  `attachments` as a JSON list of ids) answers with SSE and the
  `X-Odysseus-Run-Id` header. `GET /api/chat/resume/{session}` replays from
  the start, and is 404 as soon as the run isn't running. Also
  `POST /api/chat/stop/{session}`, which needs the run's own
  `X-Odysseus-Run-Id`; a stopped stream just ends, without `[DONE]`,
  and `GET /api/chat/stream_status/{session}`. Runs live in server memory:
  a restart loses them. Trap: web search is off unless
  `allow_web_search=true` is sent, but the shell is on unless
  `allow_bash` says no, so SlopBuddy leaves it to the account's rights.
- Events: `delta` (with `thinking`), `tool_start`, `tool_progress`,
  `tool_output`, `ask_user`, `final_response` (replaces the text so far),
  `message_saved`, `event: error`, `[DONE]`. They carry no sequence number,
  so a resume rebuilds the turn from empty; the client numbers them by
  their place in the stream.
- Approvals: `ask_user` with `kind: "tool_approval"`, `approval_id`,
  `action` and `options`; valid for 10 minutes. Answer with another
  `POST /api/chat_stream` carrying `tool_approval_id` and
  `tool_approval_decision`. Trap: `approve` means the whole chat;
  `approve_task` means this task, or once when its label says "Allow once".
- Models: `GET /api/companion/models`; the choice is saved on the session
  with `PATCH` (`model`, `endpoint_url`, `endpoint_id` together), and
  each run takes `selected_model` and `selected_endpoint_id`.
- Photos: `POST /api/upload` (multipart `files`), then the ids.
- Scheduled, sign-in only: `GET /api/tasks?include_last_run=true`,
  `POST /api/tasks/{id}/run` (409 while it runs), `/pause`, `/resume`, and
  `DELETE /api/tasks/{id}`. `scheduled_day` counts from Monday = 0; no
  `timezone` means UTC. Trap: until `tasks_opened` is set (opening Tasks in
  the web app), listing switches paused built-in tasks back on; SlopBuddy
  says so when a pause doesn't stick.

## OpenAI-compatible API notes

- `GET {base}/models` (`data[].id`). Converge adds `context_length` and
  `converge: {kind: model|persona, title, description}`; personas also
  carry `owned_by: "persona"`.
- `POST {base}/chat/completions` with `stream: true` and
  `stream_options.include_usage`; SSE `data:` chunks until `[DONE]`,
  `choices[].delta.content`, `reasoning_content` or `reasoning`,
  `finish_reason`, a final chunk with `usage`. An `error` object in a
  chunk ends the answer as failed.
- Photos (38): a user message's `content` becomes
  `[{"type":"text","text":...},{"type":"image_url","image_url":{"url":"data:image/jpeg;base64,..."}}]`,
  the common OpenAI vision shape; a model that can't read images answers
  with an error.
- Converge waits up to 600 s for the first byte and 120 s between chunks;
  the streaming client reads for up to 10 minutes and has no call timeout.

## Build and checks

```sh
make test          # protocol + app unit tests, Robolectric end-to-end with screenshots
make screenshots   # pictures of every screen -> build-output/screenshots/
make release       # signed release APK (make keystore once)
```

`ScreenshotTest` runs the real app (root, hub, OkHttp, SSE) against
`FakeHermes`, a MockWebServer with Hermes 1.0 shapes; the approval
screenshot doubles as the end-to-end test of connect, start a run, stream,
and get asked. `OdysseusHubTest` and the Odysseus pictures do the same
against `FakeOdysseus` (1.0.4 shapes), both ways to connect. The Chats pictures run against `FakeConverge` (personas,
reasoning, usage, a title); `ChatHubTest` covers saving, stop, failure,
regenerate, edit, titles, search and the photo window against it with an
in-memory Room; `ChatDbMigrationTest` builds a version 1 database from
its exported schema and opens it with the current code. `BackupTest`
covers the file format (chunk edges, wrong passphrase, every kind of
tampering), restoring each section separately and together, merge rules,
resealed keys and automatic backups. README pictures are copies of these
in `docs/screenshots/`.

## Milestones

- **M1, built 2026-12-11, device-untested.** Connect a Hermes agent (key
  in the Keystore, address policy, local network permission), list,
  rename, pin, delete sessions, talk to the agent over `/v1/runs` with
  steps, thinking, approvals, steer and stop, runs that survive the
  screen and the process. Light and dark. Connect and approvals confirmed
  on a Pixel 2026-12-11.
- **M2: Chats, built 2026-12-11, device-untested.** Chat servers (20),
  history in Room with search (21), streaming with stop (22), round
  chats look (23), folded reasoning (24), context meter (25), auto
  titles (26), regenerate and edit (27), model and persona picker.
- **M3: Away from the app, built 2026-12-11; notifications and lock-screen
  approval confirmed on a Pixel the same day.** Work
  service while something runs, notifications for needs you, finished and
  chat answers (28), Allow once / Don't allow from the notification after
  unlock (29).
- **M3.5: Agent depth, built 2026-12-11, device-untested.** Model per
  session (33) and scheduled jobs (34).
- **M3.6: Share and photos, built 2026-12-13, device-untested.** Share
  to SlopBuddy (36) and photos to the agent (37).
- **M3.7: Photos in chats and backups, built 2026-12-13, device-untested.**
  Photos in chats (38), encrypted backups with restore per section and
  daily backups to a folder (39), the no-server boundary (40).
- **M4: Odysseus agents, built 2027-01-01 (43).** In order: the shared agent
  interface with Hermes behind it (built 2027-01-01); the Odysseus client with both ways
  to connect, sessions, runs, approvals, models and photos (connecting
  confirmed on a real 1.0.7, the rest not yet); scheduled tasks (untested
  on a real Odysseus).
- **Later.** Native Anthropic Messages API; app lock and FLAG_SECURE
  option; per-agent certificate pinning; files from the agent (parked
2026-12-13: Hermes's API serves none, a read-only file server per
deployment was weighed); a small documented decrypt script for backups
on a laptop; tablet layout;
  subagent events; F-Droid.
