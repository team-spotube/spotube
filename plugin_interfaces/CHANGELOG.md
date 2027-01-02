# Changelog

## 0.4.0 - 2027-01-02

### Added

- Add `WebViewOptions` (`userAgent`, `headers`, `supportZoom`) and the overloads `WebViewAPI.navigateTo(url, options)` and `WebViewAPI.navigateToHTML(html, options)`, for example for sites that offer no login to the platform's own User-Agent (#3347). `headers` takes only `Accept`, `Accept-Language` and `Content-Language`. Plugins using them must declare `"apiVersion": "0.4.0"`.
- Add optional `canvasUrl` to `LyricsResponse` for short, looping, silent canvas videos shown behind lyrics or in place of cover art.
- Add optional `headers` map to `AudioStream` (`Lossy` and `Lossless`) so audio plugins can supply custom HTTP headers forwarded by the host when fetching streams (#3403).

### Changed

- Bump the plugin interfaces artifact and Spotube plugin API to `0.4.0`. Plugins built for earlier versions keep working.

### Fixed

- Opening the WebView while it is already open no longer crashes the app; the call is ignored and logged.
- Messages and page URLs from a WebView that was just closed no longer reach the plugin that opens it next.

## 0.3.0 - 2026-12-11

### Added

- Add `CoreAPI.configure()` suspend function (with a default no-op implementation) for plugins to open a WebView-based configuration UI when declared with `"configurable": true` in `plugin.json`.
- Add `WebViewAPI.webviewClosedFlow()` so plugins can detect when the user closes the WebView.

### Changed

- Bump the plugin interfaces artifact and Spotube plugin API to `0.3.0`.

## 0.2.0 - 2026-11-20

### Added

- Add the Zipline `NewPipeAPI` host service for fallback YouTube searches and video stream extraction.
- Add serializable search-kind, search-result, and video-info models to the plugin interface.

### Changed

- Bump the plugin interfaces artifact and Spotube plugin API to `0.2.0`. Plugins requesting NewPipe must declare the `newpipe` capability.
