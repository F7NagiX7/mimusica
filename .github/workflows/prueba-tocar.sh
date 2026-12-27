#!/bin/bash
PKG=com.caleb.mimusica
: > tocar.log
exec > >(tee -a tocar.log) 2>&1
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell mkdir -p /sdcard/Music
adb push prueba.mp3 /sdcard/Music/prueba.mp3
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Music/prueba.mp3 | tail -1
adb shell content insert --uri content://media/external/audio/media --bind _data:s:/sdcard/Music/prueba.mp3 --bind _display_name:s:prueba.mp3 --bind title:s:Prueba --bind artist:s:Tono --bind is_music:i:1 --bind duration:i:60000 --bind mime_type:s:audio/mpeg --bind _size:i:960965
sleep 5
adb logcat -c
adb shell am start -W -n $PKG/.MainActivity
sleep 12
dump() { adb shell uiautomator dump /data/local/tmp/u.xml >/dev/null 2>&1; adb pull /data/local/tmp/u.xml u.xml >/dev/null 2>&1; }
dump
echo "== textos en pantalla =="
grep -o 'text="[^"]\+"' u.xml | head -40
# toca el primer texto que sea Prueba
python3 - <<'PY' > tap.txt
import re
s=open('u.xml',encoding='utf8').read()
for m in re.finditer(r'text="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',s):
    if 'rueba' in m.group(1):
        x=(int(m.group(2))+int(m.group(4)))//2; y=(int(m.group(3))+int(m.group(5)))//2
        print(x,y); break
PY
echo "== toque: $(cat tap.txt)"
if [ -s tap.txt ]; then adb shell input tap $(cat tap.txt); else adb shell input tap 300 400; fi
sleep 8
dump
echo "== textos después =="
grep -o 'text="[^"]\+"' u.xml | head -30
echo "== LOGCAT errores =="
adb logcat -d | grep -i -B2 -A25 "FATAL EXCEPTION\|NoSuchMethod\|NoClassDef\|VerifyError\|VFY\|Could not find\|Failed to resolve\|Failed to verify" | head -200
echo "== proceso =="
adb shell ps | grep mimusica
exit 0
