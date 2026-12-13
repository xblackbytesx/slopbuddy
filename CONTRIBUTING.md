# Contributing to SlopBuddy

Thanks for looking.

## Before you start

- **Read [AGENTS.md](AGENTS.md).** It holds the decisions the app follows
  and why. A change that goes against one starts as an issue, not a pull
  request.
- **Wire formats live in `protocol/`.** It is plain Kotlin without
  Android, so a new endpoint or event comes with a JVM test there first.

## Set up

Everything runs in Docker, so you don't need the Android SDK installed.

```sh
make build    # debug APK -> build-output/slopbuddy-debug.apk
make release  # signed release APK, the one to use day to day
```

For an agent to test against, run
[Hermes Agent](https://github.com/NousResearch/hermes-agent) 1.0 or newer
with the API server on and `API_SERVER_KEY` set. Over plain `http://` the
app only accepts local and VPN addresses, so use your machine's LAN
address.

## Check it

```sh
make test         # protocol and app tests, end-to-end against a fake Hermes
make lint         # Android lint
make screenshots  # every screen, light and dark -> build-output/screenshots/
```

`ScreenshotTest` drives the real app against `FakeHermes` (a
MockWebServer that answers like Hermes 1.0). When you change a screen,
look at its pictures before and after, and copy the ones the README uses
into `docs/screenshots/`. CI runs the tests and builds the APK on every
push.

## House rules

- **Trust first.** Nothing that weakens decisions 8, 9, 18 or 19 to make
  something look nicer.
- **No monospace outside code.** The app is for people, not terminals.
- **Motion means something.** No idle animation except an agent at work.
- **Writing:** American English, plain sentences, no em dashes.
- **License:** contributions are accepted under the AGPL-3.0-or-later,
  like the rest of SlopBuddy. New source files start with the two header
  lines the others have (SPDX identifier and copyright). A new library in
  the APK goes into `Legal.components` with its license (decision 41).
- **New decisions** go into AGENTS.md with the date and the reason, in
  the same pull request as the code.

## Releases

1. `make keystore` once. Keep the key safe: every update must be signed
   with it. Add the secrets it prints to the GitHub repo.
2. Bump `versionName` and `versionCode` in `app/build.gradle.kts`.
3. Optionally record a Baseline Profile on a phone:
   `make baseline-profile ADB_DEVICE=<ip>:<port>`, and commit
   `app/src/main/generated/baselineProfiles/`.
4. Tag `vX.Y.Z`. CI attaches the signed APK to the release.

## License

By contributing you agree that your work is released under the
[AGPL-3.0-or-later](LICENSE).
