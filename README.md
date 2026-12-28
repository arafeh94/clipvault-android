# ClipVault for Android

A keyboard that keeps what you copy. Text and pictures you copy anywhere on the phone show up in the keyboard, one tap away.

- **Recent**: the newest 500 copies, kept on the phone
- **Pins, tags and folders** for what you use often, with notes
- **Search** from the keyboard: Enter pastes the first result
- A new copy shows above the keys: tap it to paste
- **Screenshots and new camera photos** too, if you turn that on. Of a photo it keeps a smaller copy, without the place where it was taken and the camera data. The photo itself stays in your gallery
- Copies that an app marks as private, such as passwords from a password manager, are not saved

The keyboard has no internet permission, so what you type stays on the phone. Only a text or a copied message that you ask it to work on goes to the AI on your own PC. That and syncing pins and the last 10 copies, saved photos included, with other devices are optional and go through [My Apps](https://github.com/arafeh94/myapps), a separate app.

## Build

```
./gradlew testDebugUnitTest assembleRelease
```

The main flow on a test phone, about 20 seconds: [tools/phone-test/flow.txt](tools/phone-test/flow.txt).

It needs JDK 21 and Android NDK 28.0.13004108. ClipVault's own code is in `app/src/main/java/com/arafeh/clipvault`.

## Built on HeliBoard

ClipVault is a changed version of [HeliBoard](https://github.com/HeliBorg/HeliBoard) 4.2, which is based on OpenBoard and the
Android keyboard. The keyboard, its layouts, suggestions and settings are the work of its authors; the clips, the app's own
screens and the look are not theirs, so please don't report ClipVault's problems to them. HeliBoard's own README is in
[HELIBOARD.md](HELIBOARD.md).

## License

GPL-3.0, like HeliBoard: see [LICENSE](LICENSE), [LICENSE-Apache-2.0](LICENSE-Apache-2.0) for the Android parts and
[LICENSE-CC-BY-SA-4.0](LICENSE-CC-BY-SA-4.0) for some icons.
