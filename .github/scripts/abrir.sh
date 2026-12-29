#!/bin/bash
# Uso: abrir.sh APK APK_DE_PRUEBAS CERTIFICADO_DEL_SERVIDOR
# Instala la app en el emulador, la abre, comprueba que siga andando y corre las pruebas.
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

adb install -r "$2"
huella=$(openssl x509 -in "$3" -outform DER | sha256sum | cut -d' ' -f1)
adb shell am instrument -w -e huella "$huella" "$PKG.test/androidx.test.runner.AndroidJUnitRunner" | tr -d '\r' | tee pruebas.log
if ! grep -q '^OK (' pruebas.log; then
    msg=$(head -c 3000 pruebas.log)
    msg=${msg//'%'/'%25'}
    echo "::error title=Pruebas en el emulador::${msg//$'\n'/'%0A'}"
    exit 1
fi
