# RP2040-Zero 6x13 Test (Vial-QMK)

- Rows: GP0, GP1, GP2, GP3, GP4, GP5
- Columns: GP7–GP15, GP26–GP29
- Diode direction: COL2ROW
- GP6 is excluded due to the reported fault; GP16 is reserved for the onboard RGB LED.
- 78 positions are initially mapped to KC_A for matrix identification.

## Bench test
Connect only one row pin to one column pin at a time (for example GP0–GP7). This simulates one pressed switch. Without diodes, do not close multiple matrix positions simultaneously because ghosting may occur. Never connect a GPIO pin to 3V3 or GND for this test.

This is a test firmware configuration, not a finished keyboard PCB configuration.
