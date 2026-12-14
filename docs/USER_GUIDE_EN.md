# Moonlight V+ feature guide

If this is your first time, follow the [connection guide](GETTING_STARTED_EN.md) to stream while your Android device and computer are on the same network. Then use the [V+ feature guide](VPLUS_FEATURES_EN.md), [backups and migration](BACKUP_AND_MIGRATION_EN.md), or [Q&A](../FAQ_EN.md) for your next step.

## Host and V+ features

We recommend [Foundation Sunshine](https://github.com/AlkaidLab/foundation-sunshine) on your computer as the companion to Moonlight V+. Ordinary Sunshine can also provide basic streaming. V+ features such as microphone forwarding and computer display control need Foundation Sunshine support. See the [compatibility guide](COMPATIBILITY_EN.md) for conditions.

## Microphone

Enable the microphone in the streaming settings and choose its initial state. Grant the Android microphone permission when prompted. The in-stream microphone button can change its state. Audio cannot be forwarded without a compatible host, permission, and a negotiated microphone channel.

## Remote networks and EasyTier

First, make sure streaming works while your Android device and computer are on the same network. To connect from elsewhere, join both devices to the same EasyTier network and check its status in the app. If it says connected but the computer does not appear, manually add the address EasyTier assigned to the computer. Check the network name and secret; see the [Q&A](../FAQ_EN.md#q-easytier-does-not-connect-when-network-secret-is-empty) for the empty-secret issue.

## Controllers, touch, and audio vibration

Enable the desired on-screen controller, touch, or motion settings in the app. Mapping, sensors, and advanced haptics depend on the connection type, firmware, Android version, and host support. Verify basic button input before testing motion or haptics. Some features require Bluetooth, USB, or sensor permissions. See the [first-generation Joy-Con notes](joycon-support.md) for their current scope.

Audio vibration can target the device, controller, or both. If it does not work, confirm that the output device can vibrate and check the audio vibration settings. Audio passthrough and the device audio path may affect the result.

## Zooming and operating the desktop

The three screen input modes are **Touch | Point | Pointer**. Touch operates the remote screen like a tablet, with multi-touch and optional touch/pointer zones. Point positions the mouse directly at your finger for clicks and drags. Pointer moves the mouse relatively as you swipe. Enable **Pan and Zoom** in the streaming menu to spread two fingers to zoom up to 10×, or pinch inward to return to 1×, where zooming out stops.

With **Pan and Zoom** enabled, gestures depend on the selected mode:

| Mode | Control the host | Pan the enlarged view |
| --- | --- | --- |
| Touch | Tap or swipe with one finger; tap two fingers together to right-click | Hold two fingers still for about half a second, then drag |
| Point | Tap to position and click; hold one finger still for about half a second, then drag host windows, files, or selections; scroll on either axis or tap to right-click with two fingers | Drag one finger without holding first |
| Pointer | Move the mouse with one finger; scroll with two fingers; tap two fingers to right-click | Hold two fingers still for about half a second, then drag |

In Point mode with the toggle enabled, drag one finger immediately to pan the view. To drag a host window, file, or selection, hold one finger still on the target for about half a second, then drag after the haptic feedback; lifting releases the left mouse button. Pausing during an established pan never turns it into a host drag. Turning the toggle off restores direct single-finger host dragging; a hold keeps the left button pressed and no longer switches to the right button. Taps still click. In every mode, tapping two fingers together once right-clicks even with the toggle off; Touch and Point position that click at the first finger.

In Touch and Pointer, moving before the hold takes effect keeps the gesture remote even after a pause. Pinching zooms in every mode. A recognized pan or pinch cancels remote contacts or dragging and ignores leftover contacts until all fingers lift. A held two-finger pan in Touch mode can transition to a pinch by changing the finger spacing. Turning the feature off, resetting the view, or switching modes also ignores held contacts until release to prevent accidental clicks.

Drag the circular arrow handle to pan the enlarged view in any mode. Its speed shares the **Pointer sensitivity** setting with the pointer, with a default of 200% (2×); direct panning gestures follow your fingers at 1:1. Select **Pointer** under **Control method** in the streaming menu to adjust **Pointer sensitivity**. Crown’s **Pointer sensitivity** changes the same value when its corresponding switch is enabled. Existing custom sensitivity is retained, and changes apply to the next drag. **Two-finger scrolling speed** adjusts both scroll axes separately from pointer sensitivity. To move the icon itself, hold it for about half a second until its border brightens, then drag it to a convenient position. Repositioning follows your finger at 1:1. Its position is remembered across toggles and streaming sessions and stays within the screen. Turning Pan and Zoom off hides the controls and disables panning and pinch zoom gestures while retaining the current zoom and position.

Zoom does not change the input mode or cursor settings. Touch, Point, and pen coordinates follow the displayed image. Pointer movement speed does not change with zoom. Presses on the black border do not produce remote clicks; remote drags started inside the video can reach the edge and release normally. Use **Reset view to fit** to restore the initial size and position while keeping the current toggle state. The screen DS5 pad retains priority within its zone. External mice and external displays retain their existing input behavior.

Two-finger horizontal scrolling in Point and Pointer follows the content: swipe left to see the right side, or right to see the left side. Scrolling works with Pan and Zoom on or off. The host application must support horizontal wheel input.

On one tested Windows host, Sunshine's virtual mouse mode produced no horizontal wheel events. Setting only Desktop's mouse mode to SendInput restored horizontal scrolling. If only vertical scrolling works, try selecting SendInput for the affected streaming application on the host, then restart the stream. This observation does not establish a problem with every virtual mouse driver; the client's direction fix still requires host support for horizontal scrolling.

## Backups and profile sharing

Use Backup and Sync to restore settings on this device, and keep the backup password safe. On a new device, pair your computers again. To share a control layout, export only its Crown profile. See [Backups and migration](BACKUP_AND_MIGRATION_EN.md) for the steps.

## Reporting a problem

Include client and host versions, Android device, resolution, frame rate, codec, HDR, bitrate, and network path. Review screenshots and logs before posting; redact host addresses, pairing data, certificates, and other private information from public issues.
