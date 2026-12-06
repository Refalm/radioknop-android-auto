# RADIOKNOP voor Android Auto & Android

De officiële, snelle en rustige Android- en Android Auto-applicatie voor [RADIOKNOP.NL](https://www.radioknop.nl) (`nl.radioknop.auto`).

## Kenmerken

- **Direct luisteren:** Hervat bij opstarten meteen de laatst gekozen radiozender (via officiële Android Auto *Playback Resumption* in de auto en direct hervatten op de telefoon).
- **Minimaal aantal tikken:** Recent afgespeelde zenders (maximaal 15) bovenaan voor direct wisselen met 1 tik, gevolgd door alle genres uit `https://www.radioknop.nl/api.php`.
- **Direct zoeken & spraakbesturing:** Live zoeken op zendernaam, genre en omschrijving op de telefoon, en ingebouwde zoek- en spraakopdrachten (Google Assistant / Gemini) op Android Auto.
- **Stuurknoppen:** *Volgende* en *Vorige* schakelen direct door je recente zenders of het actief gekozen genre.
- **24-uurs schijfcache (*stale-while-revalidate*):** Start altijd direct uit lokale cache en ververst na 24 uur stil op de achtergrond; ondersteunt zowel `https://`- als `http://`-radiostreams.
- **Tweetalig & privacyvriendelijk:** Nederlands en Engels, geen accounts, geen tracking en geen advertenties (zie [PRIVACY.md](PRIVACY.md)).

## HIG-prioriteit

- **Android Auto:** [Android for Cars](https://developer.android.com/cars/) → [elementary OS HIG](https://docs.elementary.io/hig) → [GNOME HIG](https://developer.gnome.org/hig/)
- **Telefoon (Android mobiel):** [Android Design (Material 3)](https://developer.android.com/design/) → [elementary OS HIG](https://docs.elementary.io/hig) → [GNOME HIG](https://developer.gnome.org/hig/)

## Ontwikkelomgeving op Bazzite (zsh)

1. **Amazon Corretto JDK 21** (via `mise` of `rpm-ostree`):

   ```zsh
   # Optie A: via mise (userspace, geen herstart nodig)
   mise use -g java@corretto-21

   # Optie B: via officiële Amazon Corretto RPM-repo + rpm-ostree
   sudo curl -Lo /etc/yum.repos.d/corretto.repo https://yum.corretto.aws/corretto.repo
   rpm-ostree install java-21-amazon-corretto-devel
   ```

2. **Android SDK & Android Studio** via Flatpak:

   ```zsh
   flatpak install flathub com.google.AndroidStudio
   ```

   Installeer in Android Studio (*SDK Manager*) minimaal **Android 17 (API 37)**, **Android SDK Platform-Tools** en onder *SDK Tools* de **Android Auto Desktop Head Unit Emulator**.

3. **Omgevingsvariabelen in `~/.zshrc`**:

   ```zsh
   export ANDROID_HOME="$HOME/Android/Sdk"
   export PATH="$ANDROID_HOME/platform-tools:$PATH"
   ```

## Bouwen en testen

```zsh
# Unit-tests (domein, cache, DataStore, Android Auto browse-tree/Media3, ViewModel)
./gradlew testDebugUnitTest

# Android Lint
./gradlew lintDebug

# Debug APK bouwen (output: app/build/outputs/apk/debug/app-debug.apk)
./gradlew assembleDebug

# Release App Bundle voor Google Play bouwen
./gradlew bundleRelease
```

## Android Auto dashboard-interface (bij handmatige APK-installatie)

De app levert een volledige Android Auto-media-interface (*Recent*, *Genres*, zenderlijsten, spraakzoekopdrachten en stuurknoppen) via `MediaLibraryService`. Als je de APK handmatig installeert (bijvoorbeeld vanuit GitHub Releases in plaats van Google Play), verbergt Android Auto de app standaard in het auto-dashboard — audio vanaf de telefoon speelt dan wel door, maar de RADIOKNOP-interface verschijnt pas na deze stappen op je telefoon:

1. Open **Instellingen → Verbonden apparaten → Verbindingsvoorkeuren → Android Auto** (of de **Android Auto**-app).
2. Scroll naar onderen en tik **10× op Versie** om de ontwikkelaarsmodus te activeren.
3. Open rechtsboven het menu (**⋮**) → **Ontwikkelaarsinstellingen** en schakel **Onbekende bronnen** in.
4. Ga terug naar de Android Auto-instellingen → **Launcher aanpassen** en controleer dat **RADIOKNOP** aangevinkt staat.
5. Herstart Android Auto (of wis de cache van de Android Auto-app) en verbind opnieuw met de auto.

Bij installatie via de **Google Play Store** (inclusief Interne Testtrack) zijn deze stappen niet nodig en verschijnt RADIOKNOP automatisch op het dashboard.

## Android Auto testen op Linux (Desktop Head Unit)

Gebruik het hulpscript [scripts/start-android-auto-sim.sh](scripts/start-android-auto-sim.sh) (detecteert automatisch je Android SDK, USB-telefoon of emulator, bouwt optioneel de debug-APK, zet `adb forward` op en start de DHU in 720p):

```zsh
# Met aangesloten USB-telefoon (of biedt aan de emulator te starten)
./scripts/start-android-auto-sim.sh

# Eerst de nieuwste debug-APK bouwen & installeren, daarna DHU starten
./scripts/start-android-auto-sim.sh --build

# Direct de Android Emulator starten + bouwen + DHU starten
./scripts/start-android-auto-sim.sh --emulator --build
```

Of handmatig:

1. Installeer de debug-APK op je Android-telefoon (`adb install -r app/build/outputs/apk/debug/app-debug.apk`).
2. Activeer op je telefoon in **Android Auto → Instellingen** de ontwikkelaarsmodus (10× tikken op het versienummer), zet **Onbekende bronnen** aan (alleen nodig bij sideloaden, niet via Google Play) en kies in het menu **Headunit-server starten**.
3. Verbind de telefoon via USB en start de Desktop Head Unit op je desktop:

   ```zsh
   adb forward tcp:5277 tcp:5277
   "$ANDROID_HOME/extras/google/auto/desktop-head-unit"
   ```

## Verspreiden

- **Fase 1 (testen met vrienden):** Gebruik bij voorkeur de **Google Play Interne Testtrack** (via `.aab`). Vrienden kunnen de app dan direct in Android Auto gebruiken zonder *Onbekende bronnen* te hoeven inschakelen. Bij handmatige APK-installatie moet *Onbekende bronnen* in Android Auto-ontwikkelaarsinstellingen aan staan.
- **Fase 2 (Google Play Store):** De app voldoet standaard aan de Android Auto *Car App Quality Guidelines*: alleen audio, geen animaties in de auto (`SA-1`), geen tekstadvertenties (`AD-1`), geen inlogmuur, spraakbesturing (`VC-1`), *Playback Resumption*, stuurknoppen en statische `content://`-artwork.

## GitHub Actions (CI & Release)

- **CI (`.github/workflows/ci.yml`):** Draait op elke push en pull request met Amazon Corretto 21: Markdown-/documentatielint (`markdownlint-cli2`), unit-tests (`testDebugUnitTest`), Android Lint (`lintDebug`) en zowel debug- als R8-releasebuilds (`assembleDebug assembleRelease`). De debug-APK wordt 14 dagen bewaard als workflow-artifact.
- **Release (`.github/workflows/release.yml`):** Draait bij elke SemVer-tag (bijv. `git tag v1.0.0 && git push origin v1.0.0`) of handmatig via *Actions → Release → Run workflow*. Publiceert automatisch een GitHub Release met APK, Google Play AAB (indien ondertekend) en `SHA256SUMS.txt`, en uploadt optioneel naar een S3-bucket.

### Optionele GitHub Secrets voor ondertekenen en S3

1. **Release-ondertekening (voor ondertekende APK & Play Store AAB):**
   Maak eenmalig een upload-keystore aan (bewaar die veilig buiten git!):

   ```zsh
   keytool -genkeypair -v \
     -keystore radioknop-release.keystore \
     -alias radioknop \
     -keyalg RSA -keysize 4096 -validity 10000
   base64 -w 0 radioknop-release.keystore
   ```

   Zet daarna in **Settings → Secrets and variables → Actions**:
   - `KEYSTORE_BASE64`: de base64-uitvoer van je keystore
   - `KEYSTORE_PASSWORD`: wachtwoord van de keystore
   - `KEY_ALIAS`: key-alias (bijv. `radioknop`)
   - `KEY_PASSWORD`: wachtwoord van de key

   *(Zijn deze secrets nog niet ingesteld, dan publiceert de release-workflow automatisch een installeerbare debug-APK zodat vrienden direct kunnen testen.)*

2. **Optionele S3-publicatie (AWS S3 of S3-compatible zoals R2 / MinIO / Scaleway):**
   - `S3_BUCKET`: naam van de bucket
   - `S3_ACCESS_KEY_ID` en `S3_SECRET_ACCESS_KEY`: upload-credentials (met `s3:PutObject` en `s3:ListBucket` voor het automatisch bijwerken van `index.html`)
   - `S3_REGION` *(optioneel, standaard `eu-west-1`)*
   - `S3_ENDPOINT` *(optioneel, alleen nodig voor S3-compatible providers)*
   - `S3_PREFIX` *(optioneel pad-voorvoegsel in de bucket, bijv. `android-auto/`)*

   Na elke upload inventariseert de release-workflow de bucket onder `S3_PREFIX` en werkt automatisch `${S3_PREFIX}index.html` bij met de nieuwste APK, alle releases en overige bestanden in de bucket.
