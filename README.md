# NFC Initializer

Program a stack of ConsultingJoe.com business cards from your Android phone. Tap each card once and move to the next when the app confirms the write.

**[Download the Android APK](https://github.com/jsammarco/nfc-initializer/releases/latest)** · Android 7.0 or later · NFC required

<img src="docs/batch-screen.png" width="320" alt="NFC Initializer showing a verified card, the ConsultingJoe.com destination, and the batch totals">

*App screen captured on an Android emulator with sample batch data.*

## Program a batch

1. Download `NFC-Initializer-v1.0.0.apk` from the release and install it. If Android prompts you, allow installation from the app you used to open the APK.
2. Turn on NFC, open **NFC Initializer**, and tap **Start batch**.
3. Hold one card to the back of the phone until **Card verified** appears. Lift it and tap the next one. If a scan is interrupted, lift the card and tap it again.
4. After the first card, pause the batch and scan it with the phone’s normal NFC reader to confirm it opens `https://ConsultingJoe.com`.

The batch total counts each verified card UID once. The app includes the failure reason when it can’t verify a card.

## Supported hardware

<img src="docs/consultingjoe-nfc-business-card.jpg" width="640" alt="Black and copper ConsultingJoe circuit-board business card with a visible NFC antenna around the Tap Here area">

*The 2026 ConsultingJoe business card programmed with NFC Initializer.*

This app targets **NXP NT3H2111W0FHKH**, the **NTAG I²C plus 1K**. It checks the chip version, initializes a blank NDEF area, writes the 872-byte Type 2 Capability Container (`E1 10 6D 00`), and stores `https://ConsultingJoe.com` as an NDEF URI. It reads both the capacity and the URL back before counting the card.

The capacity bytes are one-time programmable over NFC. Cards with a different capacity or an existing different NDEF message are skipped. The app leaves NFC access writable. [NXP datasheet](https://www.nxp.com/docs/en/data-sheet/NT3H2111_2211.pdf) · [NXP memory configuration example](https://www.nxp.com/docs/en/application-note/AN11786.pdf#page=4)

## Build from source

Use Android Studio with **Android SDK Platform 35** and **JDK 17 or later**, or run the Gradle wrapper with `ANDROID_HOME` pointing to your SDK.

```sh
./gradlew :app:assembleDebug
```

On Windows, run `gradlew.bat :app:assembleDebug`. The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.
