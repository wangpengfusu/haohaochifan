# Asset Credits

## Upstream

好好吃饭 is forked from [Fud AI](https://github.com/apoorvdarshan/fud-ai) by Apoorv Darshan (MIT License).

## Barcode nutrition

Barcode product lookups are powered by the [Open Food Facts](https://world.openfoodfacts.org) database, queried live via its public API. Open Food Facts data is available under the [Open Database License (ODbL)](https://opendatacommons.org/licenses/odbl/1-0/). 好好吃饭 does not bundle the database: nutrition facts are fetched per scanned barcode. The Add Food sheet can also query Open Food Facts live by product/brand search string when that source is on (on by default; switch it off in Settings or on the search's databases heading; same ODbL terms, query only: never diary data). Product photos shown in the barcode review sheet are fetched per barcode from Open Food Facts' image CDN (`images.openfoodfacts.org`) and are CC BY-SA 3.0; 好好吃饭 displays them privately on your device with in-app attribution (the "Data & photo: Open Food Facts" line links to the product page) and never redistributes them.

## Food databases (offline search)

The Add Food sheet reads two bundled offline databases, each under its own license: results keep a provenance badge so the source is never ambiguous:

- **USDA FoodData Central** (Foundation + FNDDS subset, CC0 / public domain): `android/app/src/main/assets/usda/usda_foods.sqlite`, rebuilt from the pinned FoodData Central bulk CSV release by `scripts/build_usda_food_index.py`. Cite USDA when redistributing.
- **Swiss Food Composition Database**: `android/app/src/main/assets/swiss/swiss_foods.sqlite`, built by `scripts/build_swiss_food_index.py`. Source: Federal authorities of the Swiss Confederation, [naehrwertdaten.ch](https://naehrwertdaten.ch). The four localized CSV files (en/de/fr/it) are downloaded into `build/swiss-sfdc/` (gitignored) from the mirror bundle shipped by the [Food You](https://github.com/maksimowiczm/FoodYou) open-source project (GPL-3.0): the underlying data is the official federal dataset, not Food You code. The mirror leaves vitamin A empty, so the builder also downloads the official XLSX per language (v7.1, `naehrwertdaten.ch` downloads) and merges `Vitamin A activity, RAE (µg)` by food name.

## Offline barcode packs (download)

The optional packs in Settings → Food & Entry → Offline product data are separate release assets on this project's Codeberg releases, never bundled into the APK:

- **usda-gtins**: USDA FoodData Central branded foods (public domain), built by `scripts/build_usda_gtin_index.py` from the pinned FoodData Central bulk release. Cite USDA when redistributing.
- **off-de**: Open Food Facts Germany slice, built by `scripts/build_off_country_index.py` from the OFF product dataset. Open Food Facts data is available under the [Open Database License (ODbL)](https://opendatacommons.org/licenses/odbl/1-0/); a derived pack is distributed with its source link (recorded in each pack manifest).

## App icon

The current icon uses the mint-green Luli artwork selected on 2026-12-14. The [vector drawing](../scripts/assets/chompass_icon_mark.svg) matches the [in-app character](../web/app/icons/luli.png). The earlier compass artwork was created by fitguy for Chompass.

Run these commands from the repository root with Pillow, resvg, a CJK font and the web development dependencies installed.

```sh
python3 scripts/generate_icons.py
python3 scripts/generate_og_image.py
npm run offline --prefix web
python3 scripts/check_brand_tokens.py
```

The icon generator builds the website vectors, small browser mark, PWA and store tiles and Android launcher layers. Android launcher backgrounds come from the adaptive XML files. The monochrome layer uses alpha cutouts for the facial details. See the [icon previews](brand/logo-system.html).

## Display numerals

Home, progress, and water numerals use [Doto](https://github.com/oliverlalan/Doto) by Óliver Lalan (The Doto Project Authors), licensed under the [SIL Open Font License 1.1](https://openfontlicense.org). The variable file is `android/app/src/main/res/font/doto.ttf`, taken from [google/fonts `ofl/doto`](https://github.com/google/fonts/tree/main/ofl/doto) (`Doto[ROND,wght].ttf`). Numerals pin wght 700 and ROND 0. Body text does not use this font.
