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
echo "===== COMPOSE (Java -> Kotlin -> Compose, captura real) =====" | tee -a selftest.log
adb shell am start -W -n $PKG/.SelfTestActivity --ei phase 3 | tee -a selftest.log
sleep 6
adb exec-out screencap -p > compose.png
pip install pillow -q 2>/dev/null
python3 - <<'PY' | tee -a selftest.log
from PIL import Image
im = Image.open("compose.png").convert("RGB")
w, h = im.size
top = im.getpixel((w//2, int(h*0.12))); seamline = im.getpixel((w//2, int(h*0.40))); bot = im.getpixel((w//2, int(h*0.95)))
print("COMPOSE pixeles arriba(sobre la costura)/costura/abajo:", top, seamline, bot, "tamaño", im.size)
ok = top[0] > top[1] + 40 and bot[1] > bot[0] + 20   # arriba: rojo (borde de abajo de la portada); abajo: verde (parte alta de la portada)
print("COMPOSE", "PASS" if ok else "FAIL")
PY
adb shell am force-stop $PKG
sleep 2
echo "===== FASE 1 =====" | tee -a selftest.log
run_phase 1
echo "===== DESINSTALAR Y REINSTALAR =====" | tee -a selftest.log
adb uninstall $PKG | tee -a selftest.log
adb install "$APK" || exit 1
echo "===== FASE 2 (app recién reinstalada) =====" | tee -a selftest.log
run_phase 2

grep -q "COMPOSE PASS" selftest.log && grep -q "DONE phase=1 PASS" selftest.log && grep -q "DONE phase=2 PASS" selftest.log
