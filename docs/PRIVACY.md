# 好好吃饭 Privacy Policy

好好吃饭 is a meal diary and fitness planner with Luli, based on [Chompass](https://codeberg.org/fitguy/chompass) and [Fud AI](https://github.com/apoorvdarshan/fud-ai). Available as an Android app and a browser PWA.

## Summary

- **No ads** - 好好吃饭 does not include AdMob or any other advertising SDK.
- **No analytics** - No usage tracking, crash analytics, or telemetry SDKs are bundled.
- **No accounts** - There is no sign-in or central user database. Optional **user-hosted sync** (WebDAV / sync JSON) is configured by you against your own server; 好好吃饭 does not operate a sync backend.
- **Local storage** - Food logs, weight history, profile, and Coach chat are stored on your device (or in the browser for the PWA).
- **Bring your own Bailian key** — Android and the PWA connect directly to Alibaba Cloud Bailian (Beijing). Model usage is charged to the account associated with your key. The optional image request for Luli costumes and food stories is off by default. See [AI data sharing by feature](#ai-data-sharing-by-feature).

## API keys

| Client | How keys are stored |
|--------|---------------------|
| **Android** | EncryptedSharedPreferences with an AES-256 master key in the Android Keystore. The keychain file is excluded from cloud backup and device transfer. |
| **PWA** | Web Crypto AES-GCM with a non-extractable wrapping key; ciphertext is kept in IndexedDB. |

Keys are decrypted in memory when you use AI features, then sent to Bailian for authentication. Encryption protects keys at rest on disk. It does not protect against malware, a rooted/jailbroken device, or a compromised browser page that can run as the app.

Clearing app data (Android) or site data (browser) removes stored keys. Reinstalling the Android app after a Keystore mismatch can also wipe keys.

## Data on your device

The app stores locally:

- Food entries, photos, favorites, and diary exports
- Weight and body-fat history
- Optional water intake log (local only; not written to Health Connect unless you use a separate app that syncs hydration)
- Profile, goals, and settings
- Coach conversation history
- Widget snapshots (Android)

**Delete All Data** (Settings) wipes app storage only. It does not remove records you previously synced to Health Connect - manage those in the Health Connect app if needed.

## Network requests

好好吃饭 may contact external services only when you use a feature that requires it:

| Feature | What is sent | Where |
|---------|----------------|-------|
| AI features (see [AI data sharing by feature](#ai-data-sharing-by-feature)) | Food photos, meal text, chat context, profile, and diary totals, depending on the feature | Alibaba Cloud Bailian (Beijing) |
| Barcode scan | Scanned barcode. When Open Food Facts has a front product photo, it is also fetched from Open Food Facts' image CDN for display on your device | Open Food Facts public API / image CDN |
| Offline barcode packs (Android) | Nothing about your scans. A one-off download fetches a static pack file (barcode → name, brand, per-100g macros) from the upstream Codeberg releases — only when you tap Download in Settings → Food & Entry → Offline product data, Wi-Fi-only by default. Scans themselves never query anywhere new | Codeberg release assets |
| Packaged-product search (Android) | The product or brand search string you type, while Open Food Facts search is on (on by default; switch it off in Settings or on the Add Food sheet's databases heading). Query only, never diary data | Open Food Facts public API |
| Food photos (barcode hint) | Barcodes decoded from food photos are looked up on Open Food Facts | Open Food Facts public API |
| Weather widget | Your chosen city name and its coordinates | Open-Meteo (openweather-style forecast API, no account) |
| Voice entry (cloud STT providers) | The recorded audio clip, only when you select Whisper / Gemini / Deepgram / AssemblyAI in Settings | Your configured STT provider. **Default voice input is on-device and sends nothing.** |
| Health Connect | Nutrition, weight, body fat, height (write); bone mass, body water, lean body mass, sleep, resting heart rate, hydration, steps, energy (read) if you enable sync | Google Health Connect **on-device** (Android 14+: system module; Android 13 and lower: optional Play Store APK). No 好好吃饭 cloud. |
| User-hosted sync | Sync document (diary, metrics, water, favorites, recipes; not API keys or food photos) | WebDAV URL you configure |
| App update check | Nothing app-specific: an anonymous check for releases in your update channel, compared locally. Runs at app start and when you open Settings → About | 好好吃饭 GitHub releases API |

Optional **Health Connect background sync** (off by default, requires an explicit background-read permission) only reads from Health Connect on-device on a periodic schedule; it sends nothing off the device. User-hosted WebDAV sync runs when you tap **Sync now**, or optionally once per day when you open the app if you enable **Sync on open**. The Android local backup option writes a sync document without photo refs as `Chompass-sync.json` in a folder you choose; depending on the provider you pick, that folder can be on this device or in a cloud service, and that provider may upload the diary. It writes on demand or once per day when you open the app and does not import the file.

On Android 14+, Health Connect is a system/Mainline module. 好好吃饭 never requires installing the old Play Store Health Connect APK on those versions, and does not require sandboxed Play. If your ROM does not expose the Health Connect service to apps, use diary / body-metrics export/import (or WebDAV) instead.
好好吃饭 does not sell or share your health data for advertising.

## AI data sharing by feature

The current Android and PWA food and chat flows use Alibaba Cloud Bailian in Beijing. A connection test sends a short text request. Turning off AI features in Settings disables food analysis and coach requests. You can still log meals manually.

| Feature | What is sent to Bailian |
|---------|--------------------------|
| Food analysis | Submitted food photos or text, potentially including your custom instructions |
| Menu recognition | The menu image and instructions for transcribing dishes and prices |
| Luli costume and origin story (off by default) | If enabled in AI settings, a separate request sends the last photo from a meal analysis or chat message. It may incur additional charges. Nutrition estimation works independently. |
| "What if?" meal impact | The meal being reviewed, diary totals and your profile |
| Coach chat | Your message and attached image, relevant conversation history, selected memories, custom instructions, profile and recent logs as needed |
| AI goal estimation | Profile, food and weight trends, and any custom instructions |
| Optional nutrient goals | Profile information |

Bailian processes requests under its service terms. A setting to save a meal photo locally controls retention on your device. Choosing to analyze the photo sends it to Bailian regardless of local retention. Exported backups may include saved photos and conversation images. Keep a copy only where you intend to share that information.

## Meal sharing

Shared meals use a `好好吃饭://` deep link with base64-encoded nutrition JSON. Links you send leave your device through the app or messenger you choose. 好好吃饭 can **import** meals shared from upstream Fud AI (`fudai://` links) but does not link outbound shares to third-party websites.

## Upstream

好好吃饭 is based on open-source software by Apoorv Darshan (upstream portions previously MIT — see [NOTICE](NOTICE.md)). 好好吃饭 is licensed under the GNU GPL v3 or later ([LICENSE](../LICENSE)).

## Contact

Source and issues: https://codeberg.org/fitguy/chompass
