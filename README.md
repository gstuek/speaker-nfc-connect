# Speaker NFC Connect

A small Android app that reads a Bluetooth speaker's NFC tag and connects to the speaker.
Made for a Sony SRS-X2 and an Oppo Find X9 Pro, where tapping the phone on the speaker
shows "not supported".

## What it does

1. **Read.** Open the app and tap the phone on the speaker's NFC mark. The app shows
   everything on the tag: tag types, each NDEF record, and the raw memory.
2. **Pair.** If the tag holds a Bluetooth address (Bluetooth handover,
   `application/vnd.bluetooth.ep.oob` or `.le.oob`), the app pairs with it.
3. **Connect sound.** It then asks Android to switch the sound to the speaker. Android
   keeps the direct "connect" call for system apps, so if it is refused the app waits for
   the speaker to connect by itself, and otherwise shows a button for Bluetooth settings,
   where one tap on the speaker finishes it.

The last speaker is remembered, so **Connect** works later without the tag.

## Building

GitHub Actions builds the APK on every push to `main` (`.github/workflows/build.yml`)
and runs the unit tests. The APK it makes is **unsigned**: the signing key is never
stored on GitHub.

The NDEF parser (`TagParser.java`) is plain Java and has unit tests:
`./gradlew testReleaseUnitTest`.

## Signing key (important for updates)

Android only installs an update over the old app if both are signed with the **same key**.
The key (`speaker-nfc-release.jks`, alias `speakernfc`) and its password are kept privately by the owner, never in this repository.

To release: take the unsigned APK from the Actions run (an artifact, and also printed as
base64 between `APK_BEGIN` and `APK_END` in the log), then sign it with that key using
`apksigner` (or any apksig-based tool), v2 scheme:

```
apksigner sign --ks speaker-nfc-release.jks --ks-key-alias speakernfc \
  --out speaker-nfc-connect.apk speaker-nfc-connect-N-unsigned.apk
```

Never make a new key, or the next APK won't install over the old one. The version number
goes up by one with every Actions run, so each new APK installs as an update.
