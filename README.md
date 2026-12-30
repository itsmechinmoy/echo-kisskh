![](assets/icon.png)
# Echo KissKH Extension

An extension for [Echo](https://github.com/brahmkshatriya/echo) to stream Asian dramas, anime, and movies from [KissKH](https://kisskh.do).

## Features

- **Home Feed**: Browse **Popular** and **Latest Updates** feeds with pagination.
- **Search & Quick Search**: Search dramas, movies, and anime by keyword or title with instant suggestions.
- **Drama Details**: View posters, synopses, airing status, countries, types, and episode counts.
- **Episode Listings**: Complete episode lists with optional filtering of unaired countdown episodes.
- **Subtitles with Automatic Decryption**: Pure-Kotlin AES-128-CBC decryption for KissKH `.txt` subtitle files (available both as player subtitles and in the Lyrics tab).
- **Share**: Direct link sharing for dramas and specific episode playback.
- **Multi-Domain Settings**: Configurable fallback domains (`kisskh.do`, `kisskh.is`, `kisskh.ovh`, `kisskh.co`, `kisskh.id`, `kisskh.la`).

## Development
Built with the [Echo extension template](https://github.com/brahmkshatriya/echo-extension-template)
as a Kotlin/Wasm package (`.ewasm`). Requires JDK 21.

```bash
./gradlew wasmWasiWasmtimeTest echoCheck echoPackage
```
The package is written to `build/echo/`.

## Author

- **itsmechinmoy** ([GitHub](https://github.com/itsmechinmoy))
