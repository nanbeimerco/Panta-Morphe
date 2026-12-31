#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail
cd "$(dirname "$0")/.."
sdk="${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK root}"
if [[ ! -f "$sdk/platforms/android-36/android.jar" ]]; then
  "$sdk/cmdline-tools/latest/bin/sdkmanager" 'platforms;android-36'
fi
mkdir -p local-build
cp "$sdk/platforms/android-36/android.jar" local-build/android.jar
cd local-build
curl -fsSL -o preference.aar https://dl.google.com/dl/android/maven2/androidx/preference/preference/1.2.1/preference-1.2.1.aar
echo '40ca8adfdb7effb61facb39bd9ca2e2f3a40d106743b0cd6dc9e21e8bedd4f85  preference.aar' | sha256sum -c -
unzip -p preference.aar classes.jar > prefs.jar
