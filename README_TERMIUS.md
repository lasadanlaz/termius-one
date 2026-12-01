# Mius One Plus (Termius-inspired TermOne Plus)

This is a copy of `termoneplus-master` with a Termius-style interface layered on
top of the original terminal emulator. SSH is now embedded in the app.

- **Application ID / package / namespace:** `com.termius.one.plus`
- **App label:** Mius One Plus
- **GitHub:** `lasadanlaz/termius-one`
- **CI:** `.github/workflows/build.yml` builds `:term:assembleDebug` on every push.
  For `v*` tags it decodes the release keystore from GitHub Secrets, builds a
  signed `:term:assembleRelease` APK and publishes it on the GitHub Release.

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
  key bar with `CTRL / ALT / TAB / ESC / ← ↑ ↓ →` above the soft keyboard. The
  bar now uses a Termux-style flat dark background, bordered monospace keys and
  an immediate ripple; all original key IDs and click handling are unchanged.

### New home screen (`com.termius.one.plus.home.HomeActivity`)
- Host cards with coloured initials and `user@host:port` details.
- Search box doubles as **Quick connect**: `user@host`, `host`,
  `ssh user@host` and `ssh -p 2222 user@host` are all parsed.
- Bottom navigation: **Hosts**, **ADB**, **Terminal** (local shell), **Settings**.
- Host overflow menu: Connect / Edit / Delete. Long-press also opens it.

### Host editor (`com.termius.one.plus.home.HostEditActivity`)
- Fields: **label, hostname or IP, username, password, port**.
- Live "SSH to ..." preview; Save and Delete behave as before.
- Hosts are stored as JSON in private SharedPreferences (`HostStore`).
  Older `user@host` entries are migrated on load.

### Embedded SSH (`com.termius.one.plus.ssh.SshTermSession`)
- Uses a stripped `com.github.mwiede:jsch:0.1.72` jar in `term/libs/` — no
  external `ssh` binary or Termux PATH setup is required.
- The handshake runs off the UI thread; pipes bridge the SSH shell channel to
  the existing terminal emulator. Terminal resize updates the remote PTY.
- Host keys are trusted on first use and stored in the app-private
  `files/known_hosts`; a changed key is rejected.
- Password and keyboard-interactive authentication are supported from the
  fields saved in the host editor. Only the host id is passed through the
  Intent; credentials stay in private storage.

### Embedded ADB over Wi-Fi (`com.termius.one.plus.adb`)
- Connect to `IP:5555` directly from the **ADB** tab. No external `adb`
  executable is used: the app implements the ADB transport, CNXN/AUTH
  negotiation, shell channels and the binary SYNC protocol in Java.
- A persistent 2048-bit RSA key is kept in app-private storage
  (`files/adb_rsa_key.pk8`). It is encoded in Android's custom public-key
  format and base64 encoded for the AUTH_PUBLICKEY response. Approve the key on
  the target once; later connections authenticate silently via the signature
  response.
- The connection screen can also open a full **ADB shell terminal window**
  using the same embedded client (`AdbTermSession`).

### ADB file manager (`AdbFileManagerActivity`)
- Browse remote directories with a path field, parent button and refresh.
- **Upload** a local document via the Android file picker (ADB `SEND`).
- **Download** a remote file to a local folder chosen with the system tree
  picker (ADB `RECV`).
- Long-press a file or folder for **Delete**, and use **New folder** for
  `mkdir`. Directory listing uses ADB `LIST`.
- Operations run off the UI thread with a progress indicator and status line.

### Screen mirroring (`com.termius.one.plus.adb.ScrcpyActivity`)
- Embedded scrcpy client (server 3.3.1 bundled in `term/src/main/assets/`), pushed
  over the internal ADB transport and decoded with `MediaCodec` on a `SurfaceView`.
  No external `scrcpy`/`adb` executable is required.
- The surface is letterboxed to the stream aspect ratio, and taps, drags and
  releases are forwarded to the target as `TYPE_INJECT_TOUCH_EVENT`.
- Toolbar overflow sends **Back**, **Home** and **Recents** key events through
  the scrcpy control channel.
- **Screen settings** offers live display power, maximum resolution
  (`Original … 1920 px`) and video bitrate (`1 … 16 Mbps`); changing either
  restarts the stream at the new values.

### Terminal connection plumbing
- `Term.java` accepts internal extras:
  - `com.termius.one.plus.HostId` — open an SSH session from `HostStore`
  - `com.termius.one.plus.InitialCommand` — command for a local shell window
  - `com.termius.one.plus.SessionTitle` — title shown in the window switcher
  - `com.termius.one.plus.AdbHost` / `AdbPort` — open an embedded ADB shell
    session

### Signed releases
The release keystore is never committed. These GitHub Secrets are used by CI:

- `KEYSTORE_BASE64` — base64-encoded JKS keystore
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`

The workflow writes a temporary `signing.properties`, builds the signed release
APK and uploads it as both an artifact and a GitHub Release asset.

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
