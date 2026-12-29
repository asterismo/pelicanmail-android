#!/bin/bash
# Instala el APK en el emulador, lo abre y comprueba que siga andando.
set -eu
PKG=io.github.asterismo.pelicanmail.debug
adb install -r "$1"
adb logcat -c
adb shell am start -W -n "$PKG/io.github.asterismo.pelicanmail.MainActivity"
sleep 8
if ! adb shell pidof "$PKG"; then
    msg=$(adb logcat -d -b crash | head -n 25)
    msg=${msg//'%'/'%25'}
    msg=${msg//$'\r'/}
    echo "::error title=La app se cierra al abrir::${msg//$'\n'/'%0A'}"
    exit 1
fi
adb shell uiautomator dump /sdcard/ui.xml >/dev/null
if ! adb shell cat /sdcard/ui.xml | grep -q PelicanMail; then
    echo "::error title=La pantalla de inicio no aparece::No se encontró el título en la pantalla."
    exit 1
fi
