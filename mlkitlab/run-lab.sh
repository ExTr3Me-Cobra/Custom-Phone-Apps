#!/bin/bash
# Installs the lab for one ABI, runs the plan, keeps the rows and every crash record.
ABI="$1"; mkdir -p lab-out
adb install --abi "$ABI" -r -t mlkitlab/build/outputs/apk/debug/mlkitlab-debug.apk
adb install -r -t mlkitlab/build/outputs/apk/androidTest/debug/mlkitlab-debug-androidTest.apk
adb shell dumpsys package com.labelrescue.mlkitlab | grep -i -m2 "primaryCpuAbi" > lab-out/abi.txt
adb logcat -c
adb logcat -G 16M
adb logcat -v time MLKITLAB:I '*:S' > lab-out/rows.txt &
adb logcat -v time DEBUG:V libc:F '*:S' > lab-out/crashes.txt &
adb shell am instrument -w -e LAB_PLAN "${LAB_PLAN:-map}" com.labelrescue.mlkitlab.test/androidx.test.runner.AndroidJUnitRunner > lab-out/instrument.txt 2>&1
sleep 5
grep -c "ROW|" lab-out/rows.txt; grep -c "|DIED|" lab-out/rows.txt; grep "END|\|START|" lab-out/rows.txt; grep -m3 -i "abort message" lab-out/crashes.txt; tail -5 lab-out/instrument.txt; cat lab-out/abi.txt
grep -q "END|" lab-out/rows.txt
