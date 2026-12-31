# Vialite Android OTG

Android wrapper for the upstream Vialite React/TypeScript configurator. It packages the Vite build in a local WebView and replaces WebHID with Android USB Host API.

Target: Android 13 tablet, USB OTG, RP2040-Zero Vial firmware VID/PID FEED:6130, Raw HID reports of 32 bytes.

The workflow clones a pinned upstream Vialite revision, applies the Android transport adapter, runs the upstream TypeScript/Vite build and packages dist/ into this app.

The initial milestone is USB permission, Vial handshake, keyboard definition and keymap reading. Editing functions require real-device verification before production use.

Based on https://github.com/tcyeee/vialite (GPL-2.0). This wrapper and modifications are distributed under GPL-2.0; see upstream for license text.

The Android build also marks the native USB bridge as a supported transport on the Vialite connect screen and disables WebHID-only silent reconnect in Android WebView.
