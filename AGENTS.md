# Quotaman

## APK signing and updates

- Quotaman 0.2.0 starts a new installation history with application ID `me.nanova.quotaman`. For in-place updates, preserve this ID and the signing certificate of the installed app. Increase `versionCode` for each distributed build. Share the same signed APK across test phones.
- The Windows debug keystore for the phone test builds is `%USERPROFILE%\.android\debug.keystore`. Its certificate SHA-256 fingerprint is `5b66d8feaeff1589ad1b9ce333306f297e7b0b6670ecfba4d84b1c05cdb2443a`, verified against the 0.1.3 and 0.1.4 phone APKs. The 0.1.2 APK used an isolated emulator key and is incompatible with that install history.
- Before sharing a debug APK, run `apksigner verify --print-certs` on the final file and the APK installed on the test phones, or a known copy of that distributed APK. Compare their certificate SHA-256 fingerprints. Use Gradle's `:app:signingReport` to check which keystore the debug variant selects. An overridden `ANDROID_USER_HOME` can cause Gradle to select or generate a different debug key. For an isolated build, configure signing with the verified keystore or sign the finished APK with it before sharing.
- On another build machine, configure the same keystore through secure storage. Keep keystores and passwords out of Git, logs, and shared build artifacts.
- For Firebase or other CI distributions, use a dedicated release keystore consistently and supply it through CI secrets. The Firebase workflow runs manually from `main` and requires release signing secrets.
- A debug build and a release build signed with different keys require separate install histories. Switching an existing installation to a different key normally requires uninstalling it, which clears local app data.

## GitHub Copilot

- Device sign-in uses the public client ID of [AI Quotaman](https://github.com/apps/ai-quotaman) in `GitHubDeviceAuth.kt`. Keep Device Flow enabled with only **Account permissions → Plan → Read-only**. No client secret or per-build GitHub configuration is needed.
- Refresh existing grants with the client ID that issued them. Build 25 allowed users to supply their own ID.
