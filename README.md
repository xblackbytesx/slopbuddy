# SlopBuddy

A calm Android app for the AI agents and models you run yourself.
Hand work to your [Hermes](https://github.com/NousResearch/hermes-agent)
or [Odysseus](https://github.com/odysseus-dev/odysseus) agent, watch it get done, and say yes or no before anything risky. Or just
chat with your own models, Converge personas included.

[![Android](https://github.com/xblackbytesx/slopbuddy/actions/workflows/android.yml/badge.svg)](https://github.com/xblackbytesx/slopbuddy/actions/workflows/android.yml)
[![Latest release](https://img.shields.io/github/v/release/xblackbytesx/slopbuddy?sort=semver)](https://github.com/xblackbytesx/slopbuddy/releases/latest)
[![License: AGPL v3](https://img.shields.io/badge/License-AGPL_v3-blue.svg)](LICENSE)
[![Android 17](https://img.shields.io/badge/Android-17-3DDC84?logo=android&logoColor=white)](#install)
[![Obtainium](https://img.shields.io/badge/Get_it_on-Obtainium-7B61FF)](#install)

<table>
  <tr>
    <td><img src="docs/screenshots/home-agents.png" alt="Your agents, each with its own portrait"></td>
    <td><img src="docs/screenshots/session.png" alt="A session: your messages on the right, the agent's answer as text, its work folded into one line"></td>
    <td><img src="docs/screenshots/session-approval.png" alt="The agent asks before deleting files, showing the exact command"></td>
  </tr>
  <tr>
    <td align="center">Your agents</td>
    <td align="center">A session</td>
    <td align="center">Asking first</td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/agent.png" alt="An agent's sessions, pinned first"></td>
    <td><img src="docs/screenshots/home-empty.png" alt="The empty state with Sir SlopALot"></td>
    <td><img src="docs/screenshots/session-dark.png" alt="A session in the dark theme"></td>
  </tr>
  <tr>
    <td align="center">Sessions</td>
    <td align="center">First start</td>
    <td align="center">Dark theme</td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/chats-home.png" alt="Chats with any model, newest first"></td>
    <td><img src="docs/screenshots/chat.png" alt="A chat with a Converge persona, its thinking folded and a context ring in the corner"></td>
    <td><img src="docs/screenshots/chat-picker.png" alt="Picking a persona or model, with descriptions and context size"></td>
  </tr>
  <tr>
    <td align="center">Chats</td>
    <td align="center">A chat</td>
    <td align="center">Personas and models</td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/scheduled.png" alt="An agent's scheduled jobs with run now and pause"></td>
    <td><img src="docs/screenshots/session-models.png" alt="Picking a model for one agent session"></td>
    <td><img src="docs/screenshots/share.png" alt="Send to: a shared link and photo, with your agents' sessions to pick from"></td>
  </tr>
  <tr>
    <td align="center">Scheduled jobs</td>
    <td align="center">A model per session</td>
    <td align="center">Share to SlopBuddy</td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/chat-photos.png" alt="A chat with a photo that is no longer sent to the model, and why"></td>
    <td><img src="docs/screenshots/backup.png" alt="Making an encrypted backup with a suggested passphrase"></td>
    <td></td>
  </tr>
  <tr>
    <td align="center">Photos in chats</td>
    <td align="center">Encrypted backups</td>
    <td></td>
  </tr>
</table>

Most AI apps look like a terminal. SlopBuddy looks like a good notebook:
warm paper, readable type, and the agent's busywork folded away until you
want to see it. It is meant for the people in your household as much as
for you.

## Features

**Agents**
- Connect a Hermes agent (1.0 or newer) with its address and API key.
  Profiles are supported.
- Connect an Odysseus agent by signing in, or with an API token for a
  limited one.
- Browse, rename, pin and delete sessions, or start a new one.
- Watch the agent work: its answer as it is written, its steps as one
  readable line ("Ran 2 commands and searched the web") that opens to
  every command and result.
- Approvals: when the agent wants to do something risky, a sheet shows
  what and the exact command. Allow it once, allow more, or not at all.
- Stop it while it works, or send a Hermes agent a follow-up to steer it.
- Show your agent photos: pick up to ten for a message. They are made
  smaller and their location and camera details are removed first.
- Share to SlopBuddy from any app: a link, some text or photos land in
  the message box of the session or chat you pick, ready to add to. Nothing
  is sent until you press Send.
- Pick another model for one session from the models your agent can use;
  the agent's default stays as it is everywhere else.
- See what your agent does on a schedule: when each job runs next, how
  its last run went, and run it now, pause, resume or delete it. For
  Odysseus this needs a sign-in. To make
  a new one, just ask your agent.
- Work keeps going when you leave the screen, lose the connection or the
  phone closes the app. SlopBuddy picks it back up where it was.
- Away from the app, a notification tells you when your agent needs you
  or is done, with its reply. Answer "Allow once" or "Don't allow" right from it, after
  unlocking the phone.

**Looks**
- Light and dark, following the phone or your choice, with an optional
  true black for OLED screens.
- Agents and chats each have their own shapes and colors, so you always
  know where you are.
- Smooth, quiet motion. Nothing moves unless it means something.

**Chats**
- Talk with any OpenAI-compatible server: Converge, LiteLLM, llama.cpp,
  vLLM, Ollama and the like. On Converge, personas come first, with their
  titles and descriptions.
- One list of chats, whatever model they are with, searchable through
  every title and message.
- Answers stream in as they are written; the model's reasoning folds into
  one quiet "Thinking" line. Stop keeps what came so far.
- Answer again, or edit your last message and resend it.
- A thin ring shows how much of the model's memory the chat fills, with a
  warning before it overflows.
- Chats name themselves after the first answer; rename them whenever.
- A quiet notification when an answer is ready while you were elsewhere.
- Switch a chat to another model or persona halfway through.
- Show the model photos. To keep answers quick, a photo goes along with
  your next two messages; after that it is marked "No longer sent", and
  one tap sends it again.

**Backups**
- One encrypted file with your connections and settings, your chats, or
  both. Save it anywhere and restore either part, or both, on a new phone.
- Or let SlopBuddy put one in a folder you choose once a day, for example
  a folder Syncthing or Nextcloud keeps in sync.

## Privacy and security

- Your API keys are encrypted with a key that never leaves the phone's
  secure hardware, and only work while the phone is unlocked.
- Chat history stays on the phone, protected by the phone's own
  encryption. Nothing goes to Android's cloud backup or device transfer;
  the only way it leaves is an encrypted backup you make.
- `https://` everywhere. Plain `http://` only to a local or VPN address
  (Tailscale and NetBird included), checked again on the actual
  connection.
- No analytics, no crash reporting, no Google services. SlopBuddy only
  talks to the servers you add.
- Agent answers can't load images or run code in the app, and every link
  shows where it goes before it opens.
- Photos are picked with Android's photo picker, so SlopBuddy never sees
  your other photos and needs no storage permission. Location and camera
  details are stripped before a photo leaves the phone.
- Backups are encrypted with a passphrase only you know (Argon2id and
  AES-256-GCM). Putting your keys in one needs your fingerprint or screen
  lock. SlopBuddy never stores the passphrase.
- Notifications follow your phone's setting for sensitive content on the
  lock screen; hidden, they only say "an agent needs you". Commands never
  appear in a notification, and answering one needs the phone unlocked.
- No push service and nothing running in the background when idle: a
  quiet notification keeps the connection open only while work is in
  progress.

[AGENTS.md](AGENTS.md) has the full security model.

## Install

You need Android 17. Add `https://github.com/xblackbytesx/slopbuddy` to
[Obtainium](https://github.com/ImranR98/Obtainium). It installs the signed
APK from the latest release and keeps it up to date. Every
[release](https://github.com/xblackbytesx/slopbuddy/releases) has the APK
attached too.

## Connecting your agent

**Hermes**

1. On the Hermes host, turn on the API server and set `API_SERVER_KEY`.
2. In SlopBuddy, tap **Connect an agent**, give it a name, and enter the
   address (for example `https://hermes.example.org` or
   `http://192.168.1.20:8642`) and the key.
3. SlopBuddy checks the agent before saving it. An agent without a key,
   or one that is too old, is turned away with the reason.

**Odysseus** (1.0.4 or newer, from `ghcr.io/odysseus-dev/odysseus`)

1. In SlopBuddy, tap **Connect an agent**, pick **Odysseus**, and enter the
   address you open it at in a browser.
2. Choose how to connect:
   - **Sign in** with your user name, password and two-step code. This is
     the full agent, approvals and scheduled tasks included. Your password is not saved, and
     you sign in again every week.
   - **API token**, made by an admin in Odysseus with the `chat` scope. It
     works until you revoke it, but can't approve actions or use mail,
     calendar, files or scheduled tasks.
3. You can switch later on the agent's page. Your sessions stay the same.

## Adding a chat server

1. In SlopBuddy, open **Chats** and tap **Add a server** (or find it in
   Settings).
2. Say what it is: **Converge** or **OpenAI-compatible**. Enter the API
   address as the server's docs give it, `/v1` included (for example
   `https://converge.example.org/v1`), and its key if it has one.
3. SlopBuddy lists the server's models with that key before saving it.

## Documentation

| | |
|---|---|
| [Contributing](CONTRIBUTING.md) | Building, tests and screenshots, releases |
| [AGENTS.md](AGENTS.md) | Design decisions with their reasons, the security model, the roadmap |

## Build

Everything runs in Docker:

```sh
make test         # unit and end-to-end tests
make screenshots  # every screen as a picture -> build-output/screenshots/
make release      # signed APK -> build-output/slopbuddy-release.apk
```

[CONTRIBUTING.md](CONTRIBUTING.md) has the rest, including how releases
are signed.

## About the pictures

The screenshots come from the tests, against pretend Hermes, Odysseus
and Converge servers. The sessions and chats in them are made up.

## License

SlopBuddy, a calm Android app for the AI agents and models you run yourself.
Copyright (C) 2026 xblackbytesx

This program is free software: you can redistribute it and/or modify it under
the terms of the GNU Affero General Public License as published by the Free
Software Foundation, either version 3 of the License, or (at your option) any
later version. It is distributed WITHOUT ANY WARRANTY. See [LICENSE](LICENSE).

Built on:

- Android Jetpack (Compose, Material 3, Navigation 3, Room, Lifecycle) and
  Guava (Apache-2.0)
- Kotlin, kotlinx.coroutines and kotlinx.serialization by JetBrains (Apache-2.0)
- OkHttp and Okio by Square (Apache-2.0)
- [Bouncy Castle](https://www.bouncycastle.org) for encrypted backups (MIT)
- [commonmark-java](https://github.com/commonmark/commonmark-java) (BSD-2-Clause)
- [Figtree](https://github.com/erikdkennedy/figtree) and
  [Fraunces](https://github.com/undercasetype/Fraunces) fonts (SIL Open Font
  License 1.1)
- The [EFF large wordlist](https://www.eff.org/dice) for suggested backup
  passphrases, by the Electronic Frontier Foundation
  ([CC BY 3.0 US](https://creativecommons.org/licenses/by/3.0/us/)); the dice
  numbers are removed

The app shows these notices and the full license texts under Settings >
About > Licenses.
