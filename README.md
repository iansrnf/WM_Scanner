# WM Scanner

Native Android prototype for scanning an analog water meter register and its small circular dial.

## What it reads

- 8 register digits total
- First 5 digits are treated as the black meter register
- Last 3 digits are treated as the red decimal register
- The circular 0-9 dial is estimated from the red pointer angle

The result is displayed as:

```text
00001.787
Dial: 9
```

## App flow

1. Open the app and allow camera permission.
2. Point the phone at the meter face.
3. Tap `Scan`, or tap `Import` to test with an existing image.
4. Review the detected register, red decimals, dial value, confidence, and raw OCR text.

## Implementation

- Java native Android app
- Programmatic Android Views UI
- CameraX preview and capture
- Google ML Kit Text Recognition for the register window
- Java red-pointer heuristic for the circular dial

The dial calibration is isolated in `WaterMeterReader.METER_DIAL_ZERO_DEGREES` so it can be tuned after collecting more photos of the same meter model.

## Build

Open this folder in Android Studio, let Gradle sync, then run the `app` configuration on a physical Android device. A real device is recommended because the app uses CameraX.
