#!/usr/bin/env bash
set -euo pipefail

# Helper script om de Android Auto Desktop Head Unit (DHU) simulatie voor RADIOKNOP te starten.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

BUILD_AND_INSTALL=false
USE_EMULATOR=false
AVD_NAME=""
DEVICE_SERIAL=""
CONFIG_ARG="default_720p"
LOCAL_PORT="5277"
CHECK_HEADUNIT_SERVER=true
EXTRA_DHU_ARGS=()

DEBUG_PACKAGE="nl.radioknop.auto.debug"
RELEASE_PACKAGE="nl.radioknop.auto"
APK_PATH="$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk"
FORWARD_ACTIVE=false

die() {
  echo "Fout: $*" >&2
  exit 1
}

info() {
  echo "==> $*"
}

resolve_sdk_dir() {
  if [[ -n "${ANDROID_HOME:-}" && -d "${ANDROID_HOME}" ]]; then
    echo "$ANDROID_HOME"
    return
  fi
  if [[ -n "${ANDROID_SDK_ROOT:-}" && -d "${ANDROID_SDK_ROOT}" ]]; then
    echo "$ANDROID_SDK_ROOT"
    return
  fi
  if [[ -f "$REPO_ROOT/local.properties" ]]; then
    local prop_dir
    prop_dir="$(grep -E '^sdk\.dir=' "$REPO_ROOT/local.properties" | head -n1 | cut -d'=' -f2- | sed 's/\\:/:/g; s/\\\\/\\/g' || true)"
    if [[ -n "$prop_dir" && -d "$prop_dir" ]]; then
      echo "$prop_dir"
      return
    fi
  fi
  if [[ -d "$HOME/Android/Sdk" ]]; then
    echo "$HOME/Android/Sdk"
    return
  fi
  die "Android SDK niet gevonden. Stel ANDROID_HOME in of zet sdk.dir in local.properties."
}

SDK_DIR="$(resolve_sdk_dir)"
ADB_BIN="$SDK_DIR/platform-tools/adb"
EMULATOR_BIN="$SDK_DIR/emulator/emulator"
DHU_DIR="$SDK_DIR/extras/google/auto"
DHU_BIN="$DHU_DIR/desktop-head-unit"
DHU_CONFIG_DIR="$DHU_DIR/config"

print_help() {
  cat <<EOF
Gebruik: $(basename "$0") [OPTIES] [-- EXTRA_DHU_OPTIES]

Start de Android Auto Desktop Head Unit (DHU) simulatie voor RADIOKNOP.

Opties:
  -b, --build               Bouw de debug-APK en installeer die eerst op het apparaat
  -e, --emulator [AVD]      Start de Android Emulator (optioneel specifieke AVD-naam)
  -s, --serial <ID>         Kies expliciet een ADB-apparaat (bij meerdere apparaten)
  -c, --config <NAAM|PAD>   DHU-config preset of .ini-bestand (standaard: default_720p)
  -p, --port <POORT>        Lokale TCP-poort voor adb forward (standaard: 5277)
      --no-check-server     Sla de controle op de Headunit-server op het apparaat over
  -h, --help                Toon deze hulp

Voorbeelden:
  ./scripts/start-android-auto-sim.sh
  ./scripts/start-android-auto-sim.sh --build
  ./scripts/start-android-auto-sim.sh --emulator --build
  ./scripts/start-android-auto-sim.sh --config default_wide
  ./scripts/start-android-auto-sim.sh --config rotary -- --input rotary

Gedetecteerde SDK: $SDK_DIR
EOF

  if [[ -d "$DHU_CONFIG_DIR" ]]; then
    echo ""
    echo "Beschikbare DHU-configs:"
    for cfg in "$DHU_CONFIG_DIR"/*.ini; do
      [[ -e "$cfg" ]] || continue
      echo "  - $(basename "$cfg" .ini)"
    done
  fi

  if [[ -x "$EMULATOR_BIN" ]]; then
    local avds
    avds="$("$EMULATOR_BIN" -list-avds 2>/dev/null || true)"
    if [[ -n "$avds" ]]; then
      echo ""
      echo "Beschikbare Android Emulators (AVD's):"
      while IFS= read -r line; do
        [[ -n "$line" ]] && echo "  - $line"
      done <<< "$avds"
    fi
  fi
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    -b|--build)
      BUILD_AND_INSTALL=true
      shift
      ;;
    -e|--emulator)
      USE_EMULATOR=true
      if [[ $# -ge 2 && "$2" != -* ]]; then
        AVD_NAME="$2"
        shift 2
      else
        shift
      fi
      ;;
    -s|--serial)
      [[ $# -ge 2 ]] || die "--serial vereist een apparaat-ID"
      DEVICE_SERIAL="$2"
      shift 2
      ;;
    -c|--config)
      [[ $# -ge 2 ]] || die "--config vereist een presetnaam of bestandspad"
      CONFIG_ARG="$2"
      shift 2
      ;;
    -p|--port)
      [[ $# -ge 2 ]] || die "--port vereist een poortnummer"
      LOCAL_PORT="$2"
      [[ "$LOCAL_PORT" =~ ^[0-9]+$ && "$LOCAL_PORT" -ge 1024 && "$LOCAL_PORT" -le 65535 ]] \
        || die "Ongeldige poort: $LOCAL_PORT (kies tussen 1024 en 65535)"
      shift 2
      ;;
    --no-check-server)
      CHECK_HEADUNIT_SERVER=false
      shift
      ;;
    -h|--help)
      print_help
      exit 0
      ;;
    --)
      shift
      EXTRA_DHU_ARGS+=("$@")
      break
      ;;
    *)
      die "Onbekende optie: $1 (gebruik --help voor opties)"
      ;;
  esac
done

[[ -x "$ADB_BIN" ]] || die "adb niet gevonden op $ADB_BIN (installeer Android SDK Platform-Tools)."
[[ -x "$DHU_BIN" ]] || die "desktop-head-unit niet gevonden op $DHU_BIN (installeer 'Android Auto Desktop Head Unit Emulator' in Android Studio SDK Manager)."

resolve_dhu_config() {
  local arg="$1"
  if [[ -z "$arg" ]]; then
    return
  fi
  if [[ -f "$arg" ]]; then
    echo "$arg"
    return
  fi
  if [[ -f "$DHU_CONFIG_DIR/$arg" ]]; then
    echo "$DHU_CONFIG_DIR/$arg"
    return
  fi
  if [[ -f "$DHU_CONFIG_DIR/${arg}.ini" ]]; then
    echo "$DHU_CONFIG_DIR/${arg}.ini"
    return
  fi
  die "DHU-config '$arg' niet gevonden (kijk met --help welke presets beschikbaar zijn)."
}

DHU_CONFIG_FILE="$(resolve_dhu_config "$CONFIG_ARG")"

list_ready_devices() {
  "$ADB_BIN" devices | awk 'NR > 1 && $2 == "device" { print $1 }'
}

list_avds() {
  [[ -x "$EMULATOR_BIN" ]] || return 0
  "$EMULATOR_BIN" -list-avds 2>/dev/null || true
}

start_emulator_and_wait() {
  [[ -x "$EMULATOR_BIN" ]] || die "Android Emulator niet gevonden op $EMULATOR_BIN."

  local target_avd="$AVD_NAME"
  if [[ -z "$target_avd" ]]; then
    target_avd="$(list_avds | head -n1)"
  fi
  [[ -n "$target_avd" ]] || die "Geen Android Emulator (AVD) gevonden. Maak er eerst een aan in Android Studio."

  local before_devices
  before_devices="$(list_ready_devices)"

  info "Android Emulator '$target_avd' starten..."
  nohup "$EMULATOR_BIN" -avd "$target_avd" >/tmp/radioknop-emulator.log 2>&1 &
  local emu_pid=$!

  info "Wachten tot emulator opstart (log: /tmp/radioknop-emulator.log)..."
  local new_serial=""
  local waited=0
  while [[ $waited -lt 120 ]]; do
    if ! kill -0 "$emu_pid" 2>/dev/null; then
      die "Emulator is vroegtijdig gestopt. Bekijk /tmp/radioknop-emulator.log"
    fi
    while IFS= read -r dev; do
      [[ -z "$dev" ]] && continue
      if [[ "$dev" == emulator-* ]] && ! grep -qxF "$dev" <<< "$before_devices"; then
        new_serial="$dev"
        break
      fi
    done < <(list_ready_devices)
    [[ -n "$new_serial" ]] && break
    sleep 1
    waited=$((waited + 1))
  done

  [[ -n "$new_serial" ]] || die "Time-out bij wachten op nieuwe emulator-verbinding via adb."

  info "Emulator gevonden ($new_serial); wachten op volledig opstarten..."
  waited=0
  while [[ $waited -lt 120 ]]; do
    local boot_done
    boot_done="$("$ADB_BIN" -s "$new_serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)"
    if [[ "$boot_done" == "1" ]]; then
      break
    fi
    sleep 1
    waited=$((waited + 1))
  done

  DEVICE_SERIAL="$new_serial"
  info "Emulator '$target_avd' ($DEVICE_SERIAL) is klaar."
}

select_device() {
  if [[ "$USE_EMULATOR" == true && -z "$DEVICE_SERIAL" ]]; then
    local running_emu
    running_emu="$(list_ready_devices | grep '^emulator-' | head -n1 || true)"
    if [[ -n "$running_emu" && -z "$AVD_NAME" ]]; then
      DEVICE_SERIAL="$running_emu"
      info "Bestaande emulator gevonden: $DEVICE_SERIAL"
      return
    fi
    start_emulator_and_wait
    return
  fi

  if [[ -n "$DEVICE_SERIAL" ]]; then
    list_ready_devices | grep -qxF "$DEVICE_SERIAL" \
      || die "Apparaat '$DEVICE_SERIAL' is niet beschikbaar via adb."
    return
  fi

  mapfile -t devices < <(list_ready_devices)

  if [[ ${#devices[@]} -eq 0 ]]; then
    local first_avd
    first_avd="$(list_avds | head -n1)"
    if [[ -n "$first_avd" && -t 0 ]]; then
      read -r -p "Geen USB-telefoon of emulator verbonden. Emulator '$first_avd' starten? [J/n] " answer
      if [[ -z "$answer" || "$answer" =~ ^[JjYy]$ ]]; then
        AVD_NAME="$first_avd"
        start_emulator_and_wait
        return
      fi
    fi
    die "Geen ADB-apparaat gevonden. Sluit een telefoon aan met USB-foutopsporing of start met --emulator."
  fi

  if [[ ${#devices[@]} -eq 1 ]]; then
    DEVICE_SERIAL="${devices[0]}"
    return
  fi

  if [[ -t 0 ]]; then
    echo "Meerdere ADB-apparaten gevonden:"
    local i=1
    for dev in "${devices[@]}"; do
      local model
      model="$("$ADB_BIN" -s "$dev" shell getprop ro.product.model 2>/dev/null | tr -d '\r' || true)"
      echo "  $i) $dev${model:+ ($model)}"
      i=$((i + 1))
    done
    local choice
    read -r -p "Kies een nummer [1-${#devices[@]}]: " choice
    [[ "$choice" =~ ^[0-9]+$ && "$choice" -ge 1 && "$choice" -le ${#devices[@]} ]] \
      || die "Ongeldige keuze."
    DEVICE_SERIAL="${devices[$((choice - 1))]}"
  else
    die "Meerdere ADB-apparaten gevonden (${devices[*]}). Geef er één op met --serial <ID>."
  fi
}

build_and_install_debug() {
  info "Debug-APK bouwen..."
  (cd "$REPO_ROOT" && ./gradlew assembleDebug)
  [[ -f "$APK_PATH" ]] || die "Debug-APK niet gevonden op $APK_PATH"
  info "Debug-APK installeren op $DEVICE_SERIAL..."
  "$ADB_BIN" -s "$DEVICE_SERIAL" install -r "$APK_PATH"
}

is_app_installed() {
  local pkg="$1"
  "$ADB_BIN" -s "$DEVICE_SERIAL" shell pm list packages "$pkg" 2>/dev/null | tr -d '\r' | grep -qxF "package:$pkg"
}

is_headunit_server_listening() {
  # Controleer eerst via ss (werkt ook op nieuwere Android-versies waar /proc/net/tcp afgeschermd kan zijn)
  local ss_out
  ss_out="$("$ADB_BIN" -s "$DEVICE_SERIAL" shell 'ss -tln 2>/dev/null' 2>/dev/null || true)"
  if grep -qE '(:5277)[[:space:]]' <<< "$ss_out"; then
    return 0
  fi

  # Fallback: poort 5277 == 0x149D in /proc/net/tcp en /proc/net/tcp6 (state 0A = LISTEN)
  local proc_out
  proc_out="$("$ADB_BIN" -s "$DEVICE_SERIAL" shell 'cat /proc/net/tcp /proc/net/tcp6 2>/dev/null' 2>/dev/null || true)"
  grep -qiE ':149D[[:space:]]+[0-9a-f:]+[[:space:]]+0A' <<< "$proc_out"
}

cleanup() {
  if [[ "$FORWARD_ACTIVE" == true && -n "$DEVICE_SERIAL" ]]; then
    "$ADB_BIN" -s "$DEVICE_SERIAL" forward --remove "tcp:$LOCAL_PORT" >/dev/null 2>&1 || true
  fi
}
trap cleanup EXIT

"$ADB_BIN" start-server >/dev/null
select_device

DEVICE_MODEL="$("$ADB_BIN" -s "$DEVICE_SERIAL" shell getprop ro.product.model 2>/dev/null | tr -d '\r' || true)"
info "Gebruik apparaat: $DEVICE_SERIAL${DEVICE_MODEL:+ ($DEVICE_MODEL)}"

if [[ "$BUILD_AND_INSTALL" == true ]]; then
  build_and_install_debug
elif ! is_app_installed "$DEBUG_PACKAGE" && ! is_app_installed "$RELEASE_PACKAGE"; then
  if [[ -t 0 ]]; then
    read -r -p "RADIOKNOP staat nog niet op $DEVICE_SERIAL. Nu debug-APK bouwen en installeren? [J/n] " answer
    if [[ -z "$answer" || "$answer" =~ ^[JjYy]$ ]]; then
      build_and_install_debug
    fi
  else
    echo "Waarschuwing: RADIOKNOP lijkt nog niet op $DEVICE_SERIAL geïnstalleerd (gebruik --build om te installeren)." >&2
  fi
fi

info "ADB-poort doorsturen: localhost:$LOCAL_PORT -> apparaat:5277"
"$ADB_BIN" -s "$DEVICE_SERIAL" forward "tcp:$LOCAL_PORT" tcp:5277
FORWARD_ACTIVE=true

if [[ "$CHECK_HEADUNIT_SERVER" == true ]]; then
  if ! is_headunit_server_listening; then
    cat <<'EOF'

Android Auto Headunit-server lijkt nog niet actief op het apparaat.
Start hem eerst op je telefoon/emulator:
  1. Open Instellingen -> Verbonden apparaten -> Verbindingsvoorkeuren -> Android Auto
     (of de Android Auto-app)
  2. Zorg dat ontwikkelaarsmodus aan staat (10x tikken op Versie) en 'Onbekende bronnen' aan staat
  3. Tik rechtsboven op het menu (⋮) -> 'Headunit-server starten'

EOF
    if [[ -t 0 ]]; then
      read -r -p "Druk op Enter zodra de Headunit-server draait (of Ctrl+C om te stoppen)... " _
    else
      echo "Waarschuwing: geen interactieve terminal; ik probeer DHU toch direct te starten." >&2
    fi
  else
    info "Android Auto Headunit-server is actief op poort 5277."
  fi
fi

DHU_CMD=("$DHU_BIN")
if [[ "$LOCAL_PORT" != "5277" ]]; then
  DHU_CMD+=("-a" "localhost:$LOCAL_PORT")
fi
if [[ -n "$DHU_CONFIG_FILE" ]]; then
  DHU_CMD+=("-c" "$DHU_CONFIG_FILE")
fi
if [[ ${#EXTRA_DHU_ARGS[@]} -gt 0 ]]; then
  DHU_CMD+=("${EXTRA_DHU_ARGS[@]}")
fi

info "Desktop Head Unit starten (${DHU_CMD[*]})..."
echo "Tip: in de DHU-terminal kun je commando's typen zoals 'day', 'night', 'keycode search' of 'exit'."
"${DHU_CMD[@]}"
