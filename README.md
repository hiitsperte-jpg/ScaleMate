# ScaleMate

A plain-Java Android app for talking to Renpho-style Bluetooth body-composition scales.

What it does:

- Scans for nearby scales over BLE and shows them in a list (ScaleScanner)
- Connects and runs the manufacturer handshake, live readings and final measurements
- Stores readings locally in a SQLite database with history browsing (ReadingsDb, HistoryActivity)
- Body math on top of the raw impedance readings (BodyMath)
- Settings and scale profile management

Supported protocol families, one class each:

- X55aaProtocol (55AA vendor family, e.g. R-MSC04)
- QnProtocol (Qn-family scales)
- MorphoProtocol

Note: the R-MSC02 advertises 55AA services but its unlock handshake was not community-confirmed at time of writing; ScaleMate tries the R-MSC04 handshake for it as the best available shot.

Build:

    gradle assembleDebug

Requirements: Android SDK 34, Java 17, minSdk 26, Gradle 8.7 / AGP 8.5.2.

The gradle wrapper jar is not committed (binary); run `gradle wrapper` once if you want to use ./gradlew, or just call a local Gradle 8.7 directly.

CI: pushing to main runs a workflow that builds a debug APK, and a commit whose message contains [release] creates a GitHub Release tagged v1.0 with the APK attached.

License: MIT.
