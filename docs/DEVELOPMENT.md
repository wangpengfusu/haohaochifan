# Development (Android)

Requirements: JDK 17+, Android SDK 36.

Distribution: single F-Droid / Codeberg build. The former **`play` flavor is disabled**. See [`DISTRIBUTION.md`](DISTRIBUTION.md).

Contributor tiers and the day-to-day command table: [`CONTRIBUTING.md`](../CONTRIBUTING.md).

## WSL / Nix (devenv)

If you use home-manager with devenv and direnv (as on WSL2 Arch + Nix), the repo provides a project environment with JDK 17 and Android SDK 36:

```bash
cd 好好吃饭
direnv allow          # first time only
devenv update         # first time only; downloads SDK (~1-2 GB without emulator)
devenv shell          # or rely on direnv auto-load after allow
# optional (also done on devenv enterShell): ./scripts/install_git_hooks.sh
```

`devenv shell` / direnv sets `core.hooksPath` to `scripts/git-hooks` (see `scripts/install_git_hooks.sh`). Packages include `uv` for parity/asset Python scripts.

Build (inside the devenv shell):

```bash
build-debug
install-debug    # assembleDebug + Windows adb install + common seed launch
build-release
```

Debug APK package: `app.chompass.debug` (`assembleDebug`).

Or from outside the shell (prefer **tasks** as the documented entry points):

```bash
devenv tasks run build:debug
devenv tasks run build:release
devenv tasks run ci:verify      # Android unit tests + parity
devenv shell -- build-debug
```

In shells where direnv does not load, run builds explicitly:

```bash
devenv shell bash -lc 'cd android && ./gradlew :app:assembleDebug'
```

For debug-scoped unit tests while iterating:

```bash
devenv shell bash -lc 'cd android && ./gradlew :app:testDebugUnitTest'
```

Reserve `debug2` (`assembleDebug2`) for side-by-side installs only.

If `platforms;android-36.1` is missing from nixpkgs, add the android-nixpkgs input:

```bash
devenv inputs add android-nixpkgs github:tadfisher/android-nixpkgs --follows nixpkgs
devenv update
```

## Generic Gradle build

```bash
cd android
./gradlew :app:assembleDebug
```

Install the debug APK (side-by-side package `app.chompass.debug`) and launch with the full power-user seed (year of food, 2y metrics, water, recipes, favorites, chat):

```bash
./scripts/install_debug.sh            # build + install + full-seed launch (WSL → Windows adb)
install-debug                         # same, inside devenv shell
./scripts/install_debug.sh --no-build # skip Gradle; install existing APK
./scripts/install_debug.sh --no-seed  # build + install + plain launch
./scripts/install_debug.sh --reseed   # skip build/install; force-stop + seed again
./scripts/install_debug.sh --slim     # old trio (year food + 30d metrics + keto)
./scripts/install_debug.sh --keto     # full seed in keto diet mode
./scripts/install_debug.sh --busy-home # full seed with extra Home cards
./scripts/install_debug.sh --wifi      # adb over Wi-Fi first (scripts/adb_wifi.sh); WSL adb owns the device
```

**Native Linux / macOS:** use host `adb` on the default port. The `ANDROID_ADB_SERVER_PORT=5038` setting and Windows `adb.exe` paths in this repo are only for the maintainer’s WSL2 + Windows USB split: ignore them if your device is visible to local `adb devices`.

First launch walks through onboarding. A free Gemini key is available at https://aistudio.google.com/apikey - configure any supported provider under **Settings -> AI Access**.

## Device testing from WSL (adb over Wi-Fi + Maestro)

Phone work can run natively in WSL — no Windows adb hop — once the device is connected to the WSL adb server (port 5038):

```bash
./scripts/adb_wifi.sh --tcpip          # preferred: cable plugged in once; switches adbd to TCP 5555
./scripts/adb_wifi.sh status           # WSL + Windows adb view, saved target, mDNS hints
./scripts/adb_wifi.sh pair IP:PORT CODE # alternative: Android 11+ wireless debugging pairing
./scripts/adb_wifi.sh connect IP:PORT  # then connect (port changes on every wireless-debugging toggle)
./scripts/adb_wifi.sh forget
```

`--tcpip` reads the phone's Wi-Fi IP over USB and saves it (`~/.config/好好吃饭/adb-wifi`); the connection survives unplugging **until the phone reboots** — rerun with the cable in after a reboot. Everything downstream then works with plain `adb`: `install_debug.sh --wifi`, logcat, `screencap`, seed intent extras.

Automated device passes use [Maestro](https://maestro.dev) YAML flows (single binary, own JRE, auto-installed pinned to `~/.local/share/好好吃饭/maestro` by `scripts/ensure_maestro.sh`):

```bash
devenv tasks run device:maestro           # build + install + seed_full + all flows
./scripts/device_pass_maestro.sh --no-build untracked   # reuse APK, one flow
./scripts/device_pass_maestro.sh --fresh  # pm clear first (fresh-state semantics)
```

- Flows live in `android/maestro/flows/*.yaml` (JUnit XML + failure screenshots land in `android/build/maestro/<ts>/`). Each flow maps to a device-pass item (`progress-range-chips`, `add-food-off-chip`, `untracked-day-mark`).
- Selectors are the German UI strings from `values-de/strings.xml` (maintainer device is de-DE). Debug builds expose Compose `testTag`s as resource-ids (`MainActivity` sets `testTagsAsResourceId` under `BuildConfig.DEBUG`), so id-based selectors are available for locale-proof flows.
- Caveats: Maestro sees only devices on the WSL adb server (not USB phones on the Windows adb); emulator-free — the runner fails fast with the `adb_wifi.sh` hint when no device is present. Perf benchmarks keep running on the physical device per `docs/PERFORMANCE.md` (maintainer-local); the emulator story (Windows-side AVD) is tracked separately.

### Release screenshots from the device

Published PNGs (README, website gallery, release attachments) are real
frames from the debug app on a phone — not JVM previews. The capture works with
WSL adb **or** the Windows `adb.exe` (auto-detected), so a USB phone is fine:

```bash
devenv tasks run device:screenshots        # capture release-screenshots/ + docs/screenshots/
devenv tasks run release:screenshots       # + refresh JVM preview references
./scripts/capture_device_screenshots.sh --no-build --no-seed --only home,progress
```

It builds/installs `app.chompass.debug`, seeds `seed_full`, pins the plum palette
+ dark/light (`screenshot_appearance`), forces the app locale to en-US for the
shot, drives tabs via `好好吃饭://go/<dest>` and sheets via uiautomator text
selectors, crops the device status bar from every exported PNG, then restores
locale/animation scales. A full run also refreshes the F-Droid listing images
(`metadata/en-US/images/phoneScreenshots/`). See
[`RELEASE.md`](RELEASE.md) § Release screenshots.

## 好好吃饭 website

The Hugo source is in [website/](../website/). Use `hugo server -s website` for a local site preview.
For a separate browser app preview, run `node web/serve.mjs` from the repository root.
For a static site build, set Hugo's `--baseURL` to the actual deployment URL and copy `web/app/` into the generated `app/` directory.

The project's source, issues, and Android previews are on [GitHub](https://github.com/wangpengfusu/haohaochifan).
Keep the Hugo version aligned with the Gradle version. The old Codeberg hosting workflow belongs to the upstream project.
