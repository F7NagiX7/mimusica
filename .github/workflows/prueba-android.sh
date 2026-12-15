#!/bin/bash
# Corre dentro del emulador. Fase 1: escribe/reemplaza/quita portadas. Luego desinstala y reinstala la app. Fase 2: comprueba que siguen.
APK=app/build/outputs/apk/selftest/app-selftest.apk
PKG=com.caleb.mimusica
: > selftest.log

run_phase() {
  adb shell pm grant $PKG android.permission.READ_MEDIA_AUDIO
  adb logcat -c
  adb shell am start -W -n $PKG/.SelfTestActivity --ei phase "$1" | tee -a selftest.log
  for i in $(seq 1 90); do
    sleep 2
    if adb logcat -d -s SELFTEST:V | grep -q "DONE phase=$1"; then break; fi
  done
  adb logcat -d -s SELFTEST:V | tee -a selftest.log
  echo "--- errores del sistema (si los hubo) ---" | tee -a selftest.log
  adb logcat -d -s AndroidRuntime:E ActivityManager:W | grep -i "mimusica\|FATAL\|Exception" | head -30 | tee -a selftest.log
}

adb install -r "$APK" || exit 1
echo "===== FASE 1 =====" | tee -a selftest.log
run_phase 1
echo "===== DESINSTALAR Y REINSTALAR =====" | tee -a selftest.log
adb uninstall $PKG | tee -a selftest.log
adb install "$APK" || exit 1
echo "===== FASE 2 (app recién reinstalada) =====" | tee -a selftest.log
run_phase 2

grep -q "DONE phase=1 PASS" selftest.log && grep -q "DONE phase=2 PASS" selftest.log
