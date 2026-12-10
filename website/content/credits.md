---
title: Credits
description: Licenses, BYOK AI providers, FOSS libraries, and data sources behind 好好吃饭.
layout: single
---

好好吃饭 is free software. This page lists what it is built on: the license, the AI providers you can bring a key for, the FOSS barcode and data stack, companion apps, and the libraries.

## License

好好吃饭 is licensed under [GPL-3.0-or-later](https://github.com/wangpengfusu/haohaochifan/blob/main/LICENSE). Created by 王鹏 and based on [Chompass](https://codeberg.org/fitguy/chompass) and [Fud AI](https://github.com/apoorvdarshan/fud-ai) by Apoorv Darshan. Upstream portions were previously MIT; that grant is preserved in [NOTICE](https://github.com/wangpengfusu/haohaochifan/blob/main/docs/NOTICE.md).

## Luli

Luli uses the Alibaba Cloud Bailian Beijing API with the key you connect in the app. See the [privacy policy](../privacy/) for request and storage details.

## Barcode scanning and food data

| Component                              | What it does                                                            | License                                  | Link                                                                        |
| -------------------------------------- | ----------------------------------------------------------------------- | ---------------------------------------- | --------------------------------------------------------------------------- |
| zxing-cpp                              | Barcode scanning on Android                                             | Apache-2.0                               | [zxing-cpp/zxing-cpp](https://github.com/zxing-cpp/zxing-cpp)               |
| zxing-wasm (vendored, 3.1.2)           | Browser barcode fallback when native BarcodeDetector is missing         | MIT (wrapper) / Apache-2.0 (zxing-cpp)   | [Sec-ant/zxing-wasm](https://github.com/Sec-ant/zxing-wasm)                 |
| Open Food Facts                        | Live product lookup by barcode and search; photos on the review sheet   | ODbL (data), photos CC BY-SA 3.0         | [world.openfoodfacts.org](https://world.openfoodfacts.org)                  |
| USDA FoodData Central (offline subset) | Offline food search on Android                                          | Public domain (CC0)                      | [FoodData Central](https://fooddatacentral.usda.gov)                        |
| Swiss Food Composition Database        | Offline food search on Android                                          | Official federal data                    | [naehrwertdaten.ch](https://naehrwertdaten.ch)                              |
| usda-gtins, off-de                     | Optional offline barcode packs; separate release assets, never in the APK | Public domain / ODbL                   | [Upstream Codeberg releases](https://codeberg.org/fitguy/chompass/releases)          |

Open Food Facts is queried live and never bundled. The USDA and Swiss databases ship inside the app, with provenance badges on results. The Swiss files are the official federal dataset, fetched via the [Food You](https://github.com/maksimowiczm/FoodYou) (GPL-3.0) mirror bundle.

## Companion apps

| App          | What it brings                                             | License | Link                                                                        |
| ------------ | ---------------------------------------------------------- | ------- | --------------------------------------------------------------------------- |
| openScale    | Weight and body composition from Bluetooth scales          | GPL-3.0 | [F-Droid: openScale](https://f-droid.org/en/packages/com.health.openscale/) |
| Gadgetbridge | Steps, exercise, and weight from wearables                 | GPL-3.0 | [gadgetbridge.org](https://gadgetbridge.org/)                               |

Both feed 好好吃饭 through Health Connect. They are not bundled and not affiliated; they are separate installs.

## Libraries and fonts

Numerals use [Doto](https://github.com/oliverlalan/Doto) by Óliver Lalan, under the [SIL Open Font License 1.1](https://openfontlicense.org). The Android app is built on Jetpack Compose, Material 3, DataStore, Health Connect, CameraX, Glance, LiteRT-LM, Coil, Vico, OkHttp, Haze, kotlinx.serialization, kotlinx.coroutines, and blessed-kotlin for Bluetooth LE. The PWA is plain Web Components with the vendored zxing-wasm build above.

The full, maintained lists: [ASSET_CREDITS.md](https://github.com/wangpengfusu/haohaochifan/blob/main/docs/ASSET_CREDITS.md) and [NOTICE.md](https://github.com/wangpengfusu/haohaochifan/blob/main/docs/NOTICE.md) in the repository.
