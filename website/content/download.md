---
title: Download
description: Open the 好好吃饭 browser PWA in any modern browser, or install the Android app from GitHub Releases.
layout: single
---

Two ways to use 好好吃饭: the **installable browser PWA**, or the **Android app**. Same diary and body-metrics JSON contracts; no cloud sync between clients.

## Web app (PWA)

Open the [好好吃饭 web app](../app/) in any modern browser on phone, tablet, or desktop. Install it to the home screen or dock for quicker access. Diary logging, progress charts, AI food entry and Coach with your own key, and shared JSON export/import with the Android app.

Works in Firefox, Safari, and other engines. **Chromium-based browsers** (Chrome, Edge, Brave, Cromite, and similar) generally have the smoothest install prompt, camera barcode, and Web Speech support.

**Android-app features not on the PWA:** Health Connect, home-screen widgets, notifications, and on-device Gemma 4.

### How to install

#### iPhone / iPad (Safari)

1. Open 好好吃饭 in **Safari** (required for a true home-screen app).
2. Tap **Share** (square with an upward arrow).
3. Choose **Add to Home Screen**, then Add.
4. Open from the **home-screen icon** (not a Safari tab) for the full-screen app.

Chrome or Firefox on iOS still use Safari’s share sheet for home-screen install. Diary and body-metrics exports use the system Share sheet when available (Save to Files / AirDrop).

#### Android (Chrome, Edge, Brave)

1. Open the browser menu (⋮).
2. Tap **Install app** or **Add to Home screen**.
3. Confirm, then open 好好吃饭 from the new icon.

Many Chromium browsers do not show an automatic install popup. Use the menu. In the PWA itself you may also see an Install banner when the browser allows it.

#### Desktop (Chrome / Edge)

1. Look for the install icon in the address bar, or open the browser menu.
2. Choose **Install 好好吃饭** (or Install app).
3. Launch from your dock, taskbar, or app launcher.

#### Firefox (Android)

1. Tap the Firefox menu (⋮).
2. Tap **Add to Home screen** or **Add app to Home screen**.
3. Confirm, then open from the new icon.

Firefox has no in-page install popup. If the menu item does nothing, set a Home app under Android Settings → Apps → Default apps (it must not be “None”). Desktop Firefox: bookmark the page; full PWA install is limited.

#### DuckDuckGo (Android)

DuckDuckGo does not fully support PWA install. Menu → **Add to Home** may create a shortcut only, and on some launchers it does nothing. For a full-screen installed app, open [the web app](../app/) in Chrome, Edge, or Brave instead.

Already installed? Open 好好吃饭 from the home-screen or dock icon (not a normal browser tab) for the full-screen shell. In the app: **Settings → Install app**.

## Android preview

Download the preview APK from [GitHub Releases](https://github.com/wangpengfusu/haohaochifan/releases). Android 8.0 or later is required. The preview uses a debug signature. The release page includes the tested source commit and SHA-256 checksums.

## After install

1. Tap **Say hello** to open Luli.
2. Use **Today’s intake** to record meals or **Fitness plan** to start with the default schedule.
3. For AI chat and photo analysis, connect your Alibaba Cloud Bailian Beijing API key in Luli.

## Migrate from Fud AI

- **File export:** In Fud AI, export your food diary as JSON. In 好好吃饭 (PWA or Android), open **Settings → Import Food Diary JSON**.
- **Health Connect:** Enable Health Connect in both apps and grant read permissions (Android app).

Weight and body data also import via **Settings → Import Weight & Body Data** (好好吃饭 JSON/CSV, openScale CSV, and common weight CSVs).

## Project

好好吃饭 is free, ad-free, and open source. Created by 王鹏.

Source and issues: [好好吃饭 on GitHub](https://github.com/wangpengfusu/haohaochifan).
