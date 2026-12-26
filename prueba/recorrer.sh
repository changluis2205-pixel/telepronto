#!/bin/bash
# Abre la app en el teléfono virtual, recorre las pantallas y saca fotos
mkdir -p fotos; P=app.telepronto
foto(){ adb exec-out screencap -p > "fotos/$1.png"; echo "foto $1"; }
toca(){ adb shell uiautomator dump /sdcard/v.xml >/dev/null 2>&1; adb pull /sdcard/v.xml v.xml >/dev/null 2>&1
  python3 - "$1" <<'P' | xargs -r adb shell input tap
import re,sys
s=open('v.xml',encoding='utf8').read()
for n in re.findall(r'<node [^>]*>',s):
    if re.search(sys.argv[1],n):
        a,b,c,d=map(int,re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n).groups()); print((a+c)//2,(b+d)//2); break
else: print('no encontre '+sys.argv[1],file=sys.stderr)
P
  sleep "${2:-2}"; }
adb logcat -c
adb shell settings put secure immersive_mode_confirmations confirmed
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb shell cmd locale set-app-locales $P --locales es-CL
adb shell am start -W -n $P/.MainActivity; sleep 5; foto 1_inicio
toca 'id/btnMenu"'; foto 2_menu
toca 'Cómo se usa'; foto 3_ayuda; adb shell input keyevent 4; sleep 1
toca 'id/btnPractice"' 3; foto 4_pregunta_voz
toca 'text="Seguir sin ella"' 4; adb shell input keyevent 4; sleep 2
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w $P.test/androidx.test.runner.AndroidJUnitRunner | tee fotos/prueba.txt
adb pull /sdcard/Android/data/$P/files/prueba fotos/
# En el teleprompter todo se mueve: se usa la tecla de volumen, que inicia y detiene
adb shell am start -W -n $P/.MainActivity; sleep 4
toca 'id/btnPractice"' 4; adb shell input keyevent 25; sleep 7; foto 6_ensayando; adb shell input keyevent 4; sleep 3
toca 'id/btnRecord"' 6; foto 7_camara; adb shell input keyevent 25; sleep 14; foto 8_grabando; adb shell input keyevent 25; sleep 5; foto 9_revision
adb shell input swipe 700 1964 200 1964 600; sleep 1; foto 10_retroceder
adb shell input tap 760 2270; sleep 7; foto 11_guardado
adb shell input keyevent 4; sleep 3; toca 'id/btnVideos"' 4; foto 12_videos
adb logcat -d > fotos/registro.txt
grep -E "FATAL|Telepronto|AndroidRuntime: (at|java|Caused|Process)|E AndroidRuntime" fotos/registro.txt | tail -40 | tee fotos/errores.txt
! grep -q "FATAL EXCEPTION" fotos/registro.txt && grep -q "^OK" fotos/prueba.txt
