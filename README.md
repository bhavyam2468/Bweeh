# Screen DVR 📼

**A dash-cam for your Android screen.** Screen DVR keeps a rolling recording of your display — like a DVR, it always holds the last stretch of footage and stitches it into MP4, so you never miss what just happened.

## Features

- ⏪ **Rolling buffer recording** — continuously captures the screen into a rolling window (`RollingBufferManager`), keeping the most recent footage ready to save
- 🎞️ **MP4 stitching** — buffer segments are joined into a single MP4 (`Mp4Stitcher`)
- 🖥️ **MediaProjection-based capture** with configurable resolution, frame rate, and bit rate
- 🔔 **Foreground recording service** — keeps recording reliably in the background
- 📱 **Jetpack Compose dashboard** — start/stop, duration display, and status at a glance

## Tech stack

- Kotlin, Android (MediaProjection API), Jetpack Compose, Kotlin flows
- Gradle (Kotlin DSL)

## Building

**Prerequisites:** Android Studio

1. Open this project in Android Studio and let it sync
2. Create a `.env` file if you use build-time env injection (see `.env.example`)
3. Run on a device/emulator and grant the screen-capture permission prompt

> A debug APK is available under `.build-outputs/`.
