# Vial OTG for Android 13

Standalone Android USB-host app for the RP2040-Zero 6x13 Vial test firmware.

## First milestone
- Detects VID/PID FEED:6130.
- Finds the interrupt Raw HID interface with 32-byte IN and OUT endpoints.
- Requests Android USB-host permission.
- Sends Vial Get Keyboard ID (0xFE, 0x00) and Get Definition Size (0xFE, 0x01).
- Displays protocol version, UID, and keyboard-definition size.

This is a transport/handshake validation build. It does not yet edit keymaps. The next milestone will parse the Vial keyboard definition and implement the 6x13 keymap read/write UI after the handshake is verified on the tablet.

## Build
From this directory: `gradle assembleDebug`.
