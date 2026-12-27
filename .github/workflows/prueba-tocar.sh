#!/bin/bash
PKG=com.caleb.mimusica
: > tocar.log
adb install -r app/build/outputs/apk/debug/app-debug.apk 2>&1 | tee -a tocar.log
adb shell mkdir -p /sdcard/Music
adb push prueba.mp3 /sdcard/Music/prueba.mp3
adb shell am broadcast -a android.intent.action.MEDIA_MOUNTED -d file:///sdcard 2>&1 | tail -1
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Music/prueba.mp3 | tail -1
sleep 10
adb logcat -c
adb shell am start -W -n $PKG/.MainActivity | tee -a tocar.log
sleep 10
adb exec-out screencap -p > inicio.png
for y in 300 380 460 540 620 700; do adb shell input tap 300 $y; sleep 3; done
adb exec-out screencap -p > despues.png
echo "===== LOGCAT =====" | tee -a tocar.log
adb logcat -d | grep -i -B2 -A25 "FATAL EXCEPTION\|NoSuchMethod\|NoClassDef\|VerifyError" | head -120 | tee -a tocar.log
adb shell pidof $PKG | tee -a tocar.log
exit 0
