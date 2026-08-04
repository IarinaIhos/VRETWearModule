# VRET — Testing Command Reference

All commands are for **Git Bash** and are self-contained, so each can be run on its own.
In PowerShell, prefix any quoted executable path with the call operator `&`.

## Device serials

```
WATCH   adb-RFATA2G5K0R-uTwTBa._adb-tls-connect._tcp    Galaxy Watch 4  (SM-R920)
PHONE   adb-R8YWC000AJW-DUl4LW._adb-tls-connect._tcp    Galaxy A04e     (SM-A042F)
```

Re-check them after any reconnect — wireless serials change:

```bash
"/c/Users/IarinaValentinaIhos/AppData/Local/Android/Sdk/platform-tools/adb.exe" devices -l
```

---

## 1. Unit tests — no device needed

```bash
cd "/c/Users/IarinaValentinaIhos/AndroidStudioProjects/VRETWearModule" && export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr" && ./gradlew test
```

Test counts per module:

```bash
cd "/c/Users/IarinaValentinaIhos/AndroidStudioProjects/VRETWearModule" && for m in wear mobile; do t=$(grep -ho 'tests="[0-9]*"' $m/build/test-results/testDebugUnitTest/*.xml 2>/dev/null | grep -o '[0-9]*' | awk '{s+=$1} END {print s}'); f=$(grep -ho 'failures="[0-9]*"' $m/build/test-results/testDebugUnitTest/*.xml 2>/dev/null | grep -o '[0-9]*' | awk '{s+=$1} END {print s}'); echo "$m: $t tests, $f failures"; done
```

Build everything without running tests:

```bash
cd "/c/Users/IarinaValentinaIhos/AndroidStudioProjects/VRETWearModule" && export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr" && ./gradlew assembleDebug
```

---

## 2. Real devices — full session

### 2.1 Install (real sensors, real Data Layer — no flags)

Watch:

```bash
cd "/c/Users/IarinaValentinaIhos/AndroidStudioProjects/VRETWearModule" && export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr" && ANDROID_SERIAL="adb-RFATA2G5K0R-uTwTBa._adb-tls-connect._tcp" ./gradlew :wear:installDebug
```

Phone:

```bash
cd "/c/Users/IarinaValentinaIhos/AndroidStudioProjects/VRETWearModule" && export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr" && ANDROID_SERIAL="adb-R8YWC000AJW-DUl4LW._adb-tls-connect._tcp" ./gradlew :mobile:installDebug
```

### 2.2 Grant watch permissions

One per sensor family from targetSdk 36 — `BODY_SENSORS` alone is not enough. Semicolons so a
failure does not stop the rest; the final `dumpsys` reports what actually took.

```bash
ADB="/c/Users/IarinaValentinaIhos/AppData/Local/Android/Sdk/platform-tools/adb.exe" && W="adb-RFATA2G5K0R-uTwTBa._adb-tls-connect._tcp" && "$ADB" -s "$W" shell pm grant com.iarinaihos.vret android.permission.health.READ_HEART_RATE; "$ADB" -s "$W" shell pm grant com.iarinaihos.vret android.permission.health.READ_OXYGEN_SATURATION; "$ADB" -s "$W" shell pm grant com.iarinaihos.vret com.samsung.android.hardware.sensormanager.permission.READ_ADDITIONAL_HEALTH_DATA; "$ADB" -s "$W" shell pm grant com.iarinaihos.vret android.permission.BODY_SENSORS; "$ADB" -s "$W" shell pm grant com.iarinaihos.vret android.permission.ACTIVITY_RECOGNITION; "$ADB" -s "$W" shell pm grant com.iarinaihos.vret android.permission.POST_NOTIFICATIONS; "$ADB" -s "$W" shell dumpsys package com.iarinaihos.vret | grep -iE "READ_HEART_RATE:|READ_OXYGEN|READ_ADDITIONAL|BODY_SENSORS:"
```

Anything still `granted=false` must be accepted in the on-device dialog.

### 2.3 Launch

```bash
"/c/Users/IarinaValentinaIhos/AppData/Local/Android/Sdk/platform-tools/adb.exe" -s "adb-RFATA2G5K0R-uTwTBa._adb-tls-connect._tcp" shell am start -n com.iarinaihos.vret/com.iarinaihos.vret.presentation.MainActivity
```

```bash
"/c/Users/IarinaValentinaIhos/AppData/Local/Android/Sdk/platform-tools/adb.exe" -s "adb-R8YWC000AJW-DUl4LW._adb-tls-connect._tcp" shell am start -n com.iarinaihos.vret/com.iarinaihos.vret.MainActivity
```

### 2.4 Logs — one terminal each

```bash
"/c/Users/IarinaValentinaIhos/AppData/Local/Android/Sdk/platform-tools/adb.exe" -s "adb-RFATA2G5K0R-uTwTBa._adb-tls-connect._tcp" logcat -s VRET_WEAR
```

```bash
"/c/Users/IarinaValentinaIhos/AppData/Local/Android/Sdk/platform-tools/adb.exe" -s "adb-R8YWC000AJW-DUl4LW._adb-tls-connect._tcp" logcat -s VRET
```

Clear both first for a clean run:

```bash
ADB="/c/Users/IarinaValentinaIhos/AppData/Local/Android/Sdk/platform-tools/adb.exe" && "$ADB" -s "adb-RFATA2G5K0R-uTwTBa._adb-tls-connect._tcp" logcat -c; "$ADB" -s "adb-R8YWC000AJW-DUl4LW._adb-tls-connect._tcp" logcat -c; echo cleared
```

### 2.5 Drive the session

Normal route: press the buttons in the phone app.

Direct route (debug builds only), bypassing the phone — the app must be **open on the watch**,
or the foreground service is blocked from starting:

```bash
"/c/Users/IarinaValentinaIhos/AppData/Local/Android/Sdk/platform-tools/adb.exe" -s "adb-RFATA2G5K0R-uTwTBa._adb-tls-connect._tcp" shell am broadcast -n com.iarinaihos.vret/com.iarinaihos.vret.debug.DebugCommandReceiver -a com.iarinaihos.vret.DEBUG_CMD --es cmd CALIBRATE
```

Swap the final word for `START`, `PAUSE`, `RESUME` or `STOP`.

### 2.6 Stop

```bash
ADB="/c/Users/IarinaValentinaIhos/AppData/Local/Android/Sdk/platform-tools/adb.exe" && "$ADB" -s "adb-RFATA2G5K0R-uTwTBa._adb-tls-connect._tcp" shell am force-stop com.iarinaihos.vret && "$ADB" -s "adb-R8YWC000AJW-DUl4LW._adb-tls-connect._tcp" shell am force-stop com.iarinaihos.vret && echo "both stopped"
```

`force-stop` does not clear the Firebase session — the phone stays signed in.

---

## 3. Diagnostics

Which sensors exist and what permission each needs:

```bash
"/c/Users/IarinaValentinaIhos/AppData/Local/Android/Sdk/platform-tools/adb.exe" -s "adb-RFATA2G5K0R-uTwTBa._adb-tls-connect._tcp" shell dumpsys sensorservice | grep -iE "heart|ppg|ecg|hrm|bio"
```

Every granted permission:

```bash
"/c/Users/IarinaValentinaIhos/AppData/Local/Android/Sdk/platform-tools/adb.exe" -s "adb-RFATA2G5K0R-uTwTBa._adb-tls-connect._tcp" shell dumpsys package com.iarinaihos.vret | grep -iE "granted="
```

Permissions actually baked into the built APK:

```bash
cd "/c/Users/IarinaValentinaIhos/AndroidStudioProjects/VRETWearModule" && BT="/c/Users/IarinaValentinaIhos/AppData/Local/Android/Sdk/build-tools/$(ls '/c/Users/IarinaValentinaIhos/AppData/Local/Android/Sdk/build-tools' | tail -1)" && "$BT/aapt2.exe" dump permissions wear/build/outputs/apk/debug/wear-debug.apk
```

Identify which device is which:

```bash
ADB="/c/Users/IarinaValentinaIhos/AppData/Local/Android/Sdk/platform-tools/adb.exe" && for s in $("$ADB" devices | grep -w device | cut -f1); do echo "$s -> $("$ADB" -s $s shell getprop ro.build.characteristics | tr -d '\r')"; done
```

Recover a stuck adb connection:

```bash
ADB="/c/Users/IarinaValentinaIhos/AppData/Local/Android/Sdk/platform-tools/adb.exe" && "$ADB" kill-server; "$ADB" start-server; "$ADB" devices -l
```

---

## 4. Emulator fallback — no real hardware

Emulator-to-emulator Data Layer pairing is **impossible**: Play Services exposes `Wearable.API`
only via the companion app, which pairs over Bluetooth only. Each side is therefore tested
standalone with synthetic signals.

### 4.1 Watch alone

```bash
cd "/c/Users/IarinaValentinaIhos/AndroidStudioProjects/VRETWearModule" && export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr" && ANDROID_SERIAL=emulator-5556 ./gradlew :wear:installDebug -PfakeSensors=true -PloopbackChannel=true
```

Drive it with the `DEBUG_CMD` broadcast from §2.5. Expect `sampleCount=15000, samplingHz=500,
complete=true` after calibration.

### 4.2 Phone alone

```bash
cd "/c/Users/IarinaValentinaIhos/AndroidStudioProjects/VRETWearModule" && export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr" && ANDROID_SERIAL=emulator-5554 ./gradlew :mobile:installDebug -PsimulatedWatch=true
```

Synthetic ECG and PPG flow through the real listeners, detection, baseline and alert logic. The
simulated patient ramps toward stress between 45 s and 90 s into the session, so alerts fire
against the calibrated baseline — a steady signal would never cross its own thresholds.

### 4.3 Start an emulator

```bash
"/c/Users/IarinaValentinaIhos/AppData/Local/Android/Sdk/emulator/emulator.exe" -avd Medium_Phone_API_36.1 -no-snapshot-load
```

```bash
"/c/Users/IarinaValentinaIhos/AppData/Local/Android/Sdk/emulator/emulator.exe" -avd Wear_OS_Large_Round -no-snapshot-load
```

`-no-snapshot-load` forces a cold boot, which clears the "device offline" state.

---

## 5. Build flags

| Flag | Effect |
|---|---|
| *(none)* | Real sensors, real Data Layer, real watch — use on hardware |
| `-PfakeSensors=true` | Watch replays synthetic signals instead of Samsung Health |
| `-PloopbackChannel=true` | Watch logs transmissions instead of sending to a phone |
| `-PsimulatedWatch=true` | Phone substitutes a synthetic watch, with a stress ramp |

---

## 6. What a healthy run looks like

**Watch log**

```
Command received: CALIBRATE
Health Tracking Service connected
Opened channel /ecg
                             ← no "tracker error" line
```

**Phone log**

```
Firebase initialised with offline persistence
Signed in as therapist@test.com
Sent command CALIBRATE
Channel opened: /ecg
Calibration summary received
Calibration finished: ~15000 ECG samples at 500 Hz
Baseline established: CalibrationProfile(...)
```

Any `PERMISSION_DENIED` means a sensor permission is missing — re-run §2.2 and check §3.
`SDK_POLICY` instead would mean app verification, which is a different problem entirely
(package name plus SHA-256 registered with Samsung) and only applies to public distribution.
