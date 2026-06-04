# volume-flashlight

Toggle your camera flashlight by holding the volume-down button — without root.

## How it works

While the screen is on, volume-flashlight uses an Android accessibility service to receive and consume volume-down key events before the system lowers the volume. When volume-down is held for 500 ms, the flashlight toggles and the phone vibrates.

Because accessibility key filtering only works while the screen is on, the app can also use [Shizuku](https://shizuku.rikka.app/) as a screen-off fallback. In that mode it reads raw evdev events from `/dev/input/` as the shell user.

## Requirements

- Android 8.0+
- Accessibility service enabled for screen-on use
- [Shizuku](https://play.google.com/store/apps/details?id=moe.shizuku.privileged.api) running with permission granted for screen-off use and the evdev monitor

## Features

- **Long press** volume-down to toggle flashlight (500 ms threshold)
- **Haptic feedback** on toggle
- **Screen-on volume protection** — accessibility consumes volume-down so the system volume is not lowered
- **Screen-off fallback** — Shizuku/evdev can still listen when accessibility key filtering is unavailable
- **Auto-detect** the volume button input device via `/proc/bus/input/devices`
- **Manual device picker** for phones where auto-detect fails
- **Start on boot** option
- **Evdev monitor** — live view of all input events with per-device filtering, useful for diagnosing which device to select

## Setup

1. Install the app and open it.
2. Tap **Start**.
3. Enable the volume-flashlight accessibility service when Android opens Accessibility settings.
4. Optional: install/start Shizuku and grant permission for screen-off toggling and the Evdev Monitor.
5. Optionally enable **Start on boot**.

While the app is active and accessibility is enabled, volume-down is reserved for the flashlight shortcut while the screen is on. Use volume-up or the system volume panel for normal volume adjustments.

If screen-off toggling doesn't respond, open the **Evdev Monitor**, hold the volume-down button, and note which device fires `KEY_VOLUMEDOWN` events. Then use **Pick input device** to select it manually.
