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

   Installeer in Android Studio (*SDK Manager*) minimaal **Android 15 (API 35)**, **Android SDK Platform-Tools** en onder *SDK Tools* de **Android Auto Desktop Head Unit Emulator**.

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

## Android Auto testen op Linux (Desktop Head Unit)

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
