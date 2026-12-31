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
pip install pillow -q 2>/dev/null
compose_check() {   # $1 = estilo (0 malla, 1 manchas), $2 = archivo de captura
  echo "===== COMPOSE estilo $1 (Java -> Kotlin -> Compose, captura real) =====" | tee -a selftest.log
  adb shell am start -W -n $PKG/.SelfTestActivity --ei phase 3 --ei style "$1" | tee -a selftest.log
  sleep 8
  adb exec-out screencap -p > "$2"
  python3 - "$1" "$2" <<'PY' | tee -a selftest.log
import sys
from PIL import Image
style, f = int(sys.argv[1]), sys.argv[2]
im = Image.open(f).convert("RGB")
w, h = im.size
top = im.getpixel((w//2, int(h*0.12))); bot = im.getpixel((w//2, int(h*0.95)))
gin = im.getpixel((w//2, 430)); gout = im.getpixel((15, 430))
print("COMPOSE estilo", style, "arriba/abajo:", top, bot, "| vidrio dentro/fuera:", gin, gout, "| tamaño", im.size)
glass_ok = sum(gin) > sum(gout) + 12
if style == 0:
    ok = top[0] > top[1] + 40 and bot[1] > bot[0] + 20 and glass_ok     # arriba rojo, abajo verde
else:
    colorful = lambda c: max(c) - min(c) > 25
    notfb = lambda c: max(abs(c[0]-18), abs(c[1]-18), abs(c[2]-18)) > 12
    ok = colorful(top) and colorful(bot) and notfb(top) and notfb(bot) and glass_ok
print("COMPOSE estilo", style, "PASS" if ok else "FAIL")
PY
  adb shell am force-stop $PKG
  sleep 2
}
compose_check 0 compose.png
compose_check 1 compose_grad.png
adb shell am force-stop $PKG
sleep 2
echo "===== FASE 1 =====" | tee -a selftest.log
run_phase 1
echo "===== DESINSTALAR Y REINSTALAR =====" | tee -a selftest.log
adb uninstall $PKG | tee -a selftest.log
adb install "$APK" || exit 1
echo "===== FASE 2 (app recién reinstalada) =====" | tee -a selftest.log
run_phase 2

echo "===== RENDIMIENTO DE LA LETRA =====" | tee -a selftest.log
adb shell am force-stop $PKG
adb logcat -c
adb shell am start -W -n $PKG/.SelfTestActivity --ei phase 4 | tee -a selftest.log
for i in $(seq 1 60); do sleep 1; adb logcat -d -s SELFTEST:V | grep -q "HOLD normal" && break; done
adb exec-out screencap -p > letra_normal.png
for i in $(seq 1 60); do sleep 1; adb logcat -d -s SELFTEST:V | grep -q "HOLD imagen" && break; done
adb exec-out screencap -p > letra_imagen.png
for i in $(seq 1 60); do sleep 2; adb logcat -d -s SELFTEST:V | grep -q "DONE phase=4" && break; done
python3 - <<'PY' | tee -a selftest.log
from PIL import Image, ImageChops
a = Image.open("letra_normal.png").convert("L"); b = Image.open("letra_imagen.png").convert("L")
bbox_a = a.point(lambda v: 255 if v > 90 else 0).getbbox(); bbox_b = b.point(lambda v: 255 if v > 90 else 0).getbbox()
d = ImageChops.difference(a, b)
px = list(d.getdata()); n = len(px)
print("LETRA tamaño", a.size, "| zona de texto normal", bbox_a, "| imagen", bbox_b)
print("LETRA píxeles distintos >40:", sum(1 for v in px if v > 40), "de", sum(1 for v in a.getdata() if v > 90), "píxeles de texto | dif. media", round(sum(px)/n, 3))
PY
adb logcat -d -s SELFTEST:V | grep "BENCH\|DONE phase=4" | tee -a selftest.log

grep -q "COMPOSE estilo 0 PASS" selftest.log && grep -q "COMPOSE estilo 1 PASS" selftest.log && grep -q "DONE phase=1 PASS" selftest.log && grep -q "DONE phase=2 PASS" selftest.log
