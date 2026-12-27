# Third-party notices

CaptionLite is an independent project. It is not affiliated with, endorsed by, or
sponsored by vivo. It replicates the idea of system-wide subtitle translation
with public Android APIs and open-source components.

The build downloads the following artifacts (they are not stored in this repository):

| Component | Source | License / notes |
|---|---|---|
| Vosk Android 0.3.47 | https://repo1.maven.org/maven2/com/alphacephei/vosk-android/0.3.47/ | Apache License 2.0 (upstream) |
| Vosk model small Chinese 0.22 | https://alphacephei.com/vosk/models | See upstream model page/license |
| Vosk model small English US 0.15 | https://alphacephei.com/vosk/models | See upstream model page/license |
| Vosk model small Japanese 0.22 | https://alphacephei.com/vosk/models | See upstream model page/license |
| JNA 5.13.0 | https://repo1.maven.org/maven2/net/java/dev/jna/jna/5.13.0/ | Dual LGPL-2.1-or-later / Apache-2.0 |
| R8 / D8 8.3.37 | https://dl.google.com/dl/android/maven2/com/android/tools/r8/ | Build tool |
| Android SDK platform android-34 | https://dl.google.com/android/repository/ | Compile-time only; Android SDK license |

## Runtime network service

`Translator.java` sends finalized recognition text to the public
MyMemory translation endpoint (`api.mymemory.translated.net`). No API key is
embedded in this project. Check MyMemory's terms and quota before heavy use.

## Audio and privacy

- Speech recognition is performed locally by Vosk.
- Captured audio is processed on the device and is not uploaded as audio.
- Only finalized text is sent to MyMemory for translation.
- System audio capture uses Android `MediaProjection` with explicit user consent.
