#!/usr/bin/env bash
# Test de l'APK complet sur émulateur : capture d'écran de l'accueil, puis d'une réponse générée.
set -x
mkdir -p shots
adb install -r out/TrHashChat-full.apk
adb logcat -c
adb shell am start -n fr.complexityai.trhash/.MainActivity --es autoprompt "Write a Python function that reverses a string."
sleep 12
adb exec-out screencap -p > shots/1_chargement.png
for i in $(seq 1 30); do
  sleep 10
  if adb logcat -d | grep -q "AndroidRuntime.*FATAL"; then break; fi
done
adb exec-out screencap -p > shots/2_reponse.png
adb logcat -d > shots/logcat_full.txt
adb logcat -d -s TrHash:* AndroidRuntime:* onnxruntime:* > shots/logcat_app.txt || true
# Écran d'accueil propre (nouvelle instance sans prompt auto)
adb shell am force-stop fr.complexityai.trhash
adb shell am start -n fr.complexityai.trhash/.MainActivity
sleep 20
adb exec-out screencap -p > shots/3_accueil.png
echo "===== LOGCAT APP ====="
grep -E "TrHash|AndroidRuntime|onnxruntime|fr.complexityai" shots/logcat_full.txt | tail -150
echo "===== FIN LOGCAT ====="
exit 0
