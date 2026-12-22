# Contributing

Reports from other tablets, styluses and casting apps are the most useful thing right now. Please keep student names and
other private details out of pictures and logs.

## Build the app
Needs JDK 17 or newer, the Android SDK and the NDK version named in `app/build.gradle`.

```bash
git clone --recurse-submodules https://github.com/Jonoalbo7/laptop-mirror.git
cd laptop-mirror
./gradlew assembleNonRootDebug   # app/build/outputs/apk/nonRoot/debug/
```

The debug build installs next to the released app.

## Test the laptop side
On Windows. This replaces the clipboard, and briefly draws a red line on the screen:

```powershell
powershell -NoProfile -STA -ExecutionPolicy Bypass -File .\laptop\test-ink-helper.ps1
```

The helpers run in Windows PowerShell 5.1, so keep the script ASCII and its C# at version 5.

## Keep it simple
The point is that a teacher can use it mid-lesson without thinking. New features should fit the one bubble, or not go in.

## Updating Moonlight
`git remote add moonlight https://github.com/moonlight-stream/moonlight-android.git`, then merge its `master`. Changes to
Moonlight's own files are marked with `Laptop Mirror`.
