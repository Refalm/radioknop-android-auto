# Privacy Policy — RADIOKNOP

RADIOKNOP (`nl.radioknop.auto`) is the official Android and Android Auto radio app for [radioknop.nl](https://www.radioknop.nl).

## Data We Collect

RADIOKNOP does **not** collect, transmit, sell, or share any personal data, usage analytics, advertising identifiers, or location data. No account or sign-in is required.

## Local Storage on Your Device

The app stores only three items locally on your device:

- A cached copy of the public station catalog from `https://www.radioknop.nl/api.php` (refreshed every 24 hours).
- Your list of recently played stations (up to 15) so playback can resume immediately when you open the app or connect Android Auto.
- Downloaded station icons (favicons) and song album covers stored temporarily in the local app cache on your device.

This data never leaves your device and is removed when you clear app cache or storage, or uninstall the app.

## Network Connections

- The app connects over HTTPS to `https://www.radioknop.nl/api.php` to retrieve the public station list.
- When you select a radio station, your device connects directly to that broadcaster's public audio stream URL.
- To display station icons, the app connects over HTTPS to Google (`www.google.com`) and, as a fallback, DuckDuckGo (`icons.duckduckgo.com`), sending only the public website domain of a radio station.
- To display album cover art for the currently playing song, the app connects over HTTPS to Apple (`itunes.apple.com`) and, as a fallback, Deezer (`api.deezer.com`), sending only the public artist and track title broadcast by the radio stream, and downloads the resulting cover image over HTTPS.

## Contact

For privacy questions, contact the owner of [radioknop.nl](https://www.radioknop.nl).
