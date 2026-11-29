# Mius One Plus (Termius-inspired TermOne Plus)

This is a copy of `termoneplus-master` with a Termius-style interface layered on
top of the original terminal engine. The emulator, sessions and native shell
code are unchanged.

- **Application ID / package / namespace:** `com.termius.one.plus`
- **App label:** Mius One Plus
- **GitHub:** `lasadanlaz/termius-one`
- **CI:** `.github/workflows/build.yml` builds `:term:assembleDebug` on every push
  and uploads the APK as an artifact.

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
- Host cards with coloured initials and connection details.
- Search box doubles as **Quick connect** (press Go / Enter):
  `user@host` starts `ssh user@host`, a full command is used as typed.
- Bottom navigation: **Hosts**, **Terminal** (local shell), **Settings**.
- Host overflow menu: Connect / Edit / Delete. Long-press also opens it.

### Host editor (`com.termius.one.plus.home.HostEditActivity`)
- Fields: label, address (`user@host`), port, optional custom command,
  and a "Local shell" switch.
- Live "Runs: ..." preview. Hosts are stored as JSON in a private
  SharedPreferences file (`com.termius.one.plus.home.HostStore`) — no new library
  dependencies were added.

### Terminal connection plumbing
- `Term.java` accepts two new internal intent extras:
  - `com.termius.one.plus.InitialCommand` — command for the new window
  - `com.termius.one.plus.SessionTitle` — title shown in the window switcher
- Tapping a host starts a new terminal window running the stored command.
  For SSH hosts this requires an `ssh` binary available in the app's PATH
  (for example OpenSSH installed in Termux and added to PATH in settings).
  This project does **not** bundle an SSH client, so it cannot reproduce
  Termius' key management / SFTP / agent features.

## Building

The build needs Android SDK 30 + build-tools 30.0.2, Gradle 6.8.1 and JDK 11
(Android Studio is easiest). Termux on its own has no Android SDK, so run:

```sh
./gradlew :term:assembleDebug
```

from Android Studio's terminal / a machine with `ANDROID_HOME` configured.
The APK will be in `term/build/outputs/apk/debug/`.

## Known limitations
- Not a literal Termius clone: no SSH engine, key store, snippets, SFTP or sync.
- IP addresses/hosts are launched through the device's shell `ssh` command.
- Key bar is always visible; it sits above the keyboard when the keyboard opens.
- Original launcher (`TermActivity`) is no longer exported externally; external
  integrations still work through the existing `OPEN_NEW_WINDOW` / `RUN_SCRIPT`
  actions handled by `RemoteInterface`.
