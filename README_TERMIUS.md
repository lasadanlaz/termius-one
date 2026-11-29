# Mius One Plus (Termius-inspired TermOne Plus)

This is a copy of `termoneplus-master` with a Termius-style interface layered on
top of the original terminal emulator. SSH is now embedded in the app.

- **Application ID / package / namespace:** `com.termius.one.plus`
- **App label:** Mius One Plus
- **GitHub:** `lasadanlaz/termius-one`
- **CI:** `.github/workflows/build.yml` builds `:term:assembleDebug` on every push,
  and publishes a GitHub Release for `v*` tags.

## What changed

### Look & feel
- New palette in `res/values/colors.xml` and `res/values-night/colors.xml`:
  deep navy background, elevated cards, soft borders, Termius blue accent,
  coloured avatar identities.
- New theme in `res/values/styles.xml` (Material Components, dark by default),
  restyled toolbar/window list/preferences plus custom typography, buttons and
  text fields.
- New terminal colour scheme **Termius Dark** (`#E6EDF3` on `#0B0F19`), made the
  default; dark theme is now the default mode.
- Terminal header has a back arrow that returns to the host list, and a bottom
  key bar with `CTRL / ALT / TAB / ESC / ← ↑ ↓ →` above the soft keyboard.

### New home screen (`com.termius.one.plus.home.HomeActivity`)
- Host cards with coloured initials and `user@host:port` details.
- Search box doubles as **Quick connect**: `user@host`, `host`,
  `ssh user@host` and `ssh -p 2222 user@host` are all parsed.
- Bottom navigation: **Hosts**, **Terminal** (local shell), **Settings**.
- Host overflow menu: Connect / Edit / Delete. Long-press also opens it.

### Host editor (`com.termius.one.plus.home.HostEditActivity`)
- Fields: **label, hostname or IP, username, password, port**.
- Live "SSH to ..." preview; Save and Delete behave as before.
- Hosts are stored as JSON in private SharedPreferences (`HostStore`).
  Older `user@host` entries are migrated on load.

### Embedded SSH (`com.termius.one.plus.ssh.SshTermSession`)
- Uses a stripped `com.github.mwiede:jsch:0.2.18` jar in `term/libs/` — no
  external `ssh` binary or Termux PATH setup is required.
- The handshake runs off the UI thread; pipes bridge the SSH shell channel to
  the existing terminal emulator. Terminal resize updates the remote PTY.
- Host keys are trusted on first use and stored in the app-private
  `files/known_hosts`; a changed key is rejected.
- Password and keyboard-interactive authentication are supported from the
  fields saved in the host editor. Only the host id is passed through the
  Intent; credentials stay in private storage.

### Terminal connection plumbing
- `Term.java` accepts internal extras:
  - `com.termius.one.plus.HostId` — open an SSH session from `HostStore`
  - `com.termius.one.plus.InitialCommand` — command for a local shell window
  - `com.termius.one.plus.SessionTitle` — title shown in the window switcher

## Building

The build needs Android SDK 30 + build-tools 30.0.2, Gradle 6.8.1 and JDK 11.
GitHub Actions does this automatically; locally run:

```sh
./gradlew :term:assembleDebug
```

The APK will be in `term/build/outputs/apk/debug/`.

## Known limitations
- No key-pair manager, SFTP, agent forwarding, snippets or sync yet.
- Passwords are stored as plaintext in app-private SharedPreferences.
- Key bar is always visible; it sits above the keyboard when the keyboard opens.
- Original launcher (`TermActivity`) is no longer exported externally; external
  integrations still work through the existing `OPEN_NEW_WINDOW` / `RUN_SCRIPT`
  actions handled by `RemoteInterface`.
