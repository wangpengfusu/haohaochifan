# 好好吃饭 distribution

王鹏 maintains the project at [好好吃饭 on GitHub](https://github.com/wangpengfusu/haohaochifan).

## Android preview

[GitHub Releases](https://github.com/wangpengfusu/haohaochifan/releases) carries the Android experience builds. Each preview is tied to a source commit and includes an APK and SHA-256 checksums. Android 8.0 or later is required. Previews use a debug signature.

See [review and packaging](REVIEW_PACKAGING.md) for the local workflow. The app checks for stable 好好吃饭 releases on GitHub. The project releases page also shows prereleases.

## Browser app

Run `node web/serve.mjs` for a local preview. Serve `web/app/` from an HTTPS origin to install it as a PWA. See [PWA development](../web/README.md).

The original Chompass F-Droid package and Codeberg downloads are upstream distributions. The package identifier and backup formats are kept for installed-app and data compatibility.
