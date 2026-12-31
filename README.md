# Hub Alert

Shows Godrej Secure Hub's person-detection alerts with the photo: full screen on the lock screen, and as a pop-up while you use the phone.

- When the phone is **locked or the screen is off**: a full-screen overlay over the lock screen (details below).
- When the phone is **unlocked and in use**: a pop-up over whatever app you're in. It comes out of the front camera hole with a bounce (a black drop stretches out of the hole, springs open into the card and settles, and goes back into the hole when it closes), sits in the top half of the screen above every notification banner (Secure Hub's included), and is mostly the photo at the photo's own shape, with nothing written over it. **Dismiss** and **Open app** sit side by side. It hides by itself after **15 seconds** and never takes over the keyboard or the rest of the screen. It is drawn through the Screen-off service (an accessibility service, which Android lets show windows above notification banners), not as a notification, and can be turned off in settings. Without that service it falls back to "Display over other apps", which Android keeps below banners, and then sits just below Secure Hub's banner.
- Plays a short sound that you choose (phone sounds or any audio file), and can vibrate.
- **Dismiss** (bottom of the screen) closes the overlay, removes the alert from the notification shade and turns the screen off.
- If you don't touch it, the screen turns off after **30 seconds** (you can change this). The Secure Hub notification stays in the shade so you can look at it later.
- Tap the photo to unlock and open the alert in Secure Hub.
- **Sleep mode**: pick a time window (for example 11:00 PM to 7:00 AM). During it Hub Alert does nothing at all: no overlay, no sound and no screen wake-up. Secure Hub's own notifications still arrive as usual.
- Material 3 design that takes its colors from your wallpaper (Material You), in light and dark themes.
- Shizuku and root are **not** needed.

<p>
  <img src="docs/overlay.png" width="250" alt="The overlay on the lock screen, with the photo, countdown and Dismiss button">
  <img src="docs/settings.png" width="250" alt="Settings, light theme">
  <img src="docs/settings-dark.png" width="250" alt="Settings, dark theme">
</p>

On your phone the colors follow your wallpaper. These screenshots use Material's standard palette.

Watched app: `com.godrej.securehub` (you can change it in the app).

## Install

1. Download `HubAlert.apk` from the [Releases](../../releases) page, copy it to the phone and open it. Allow "Install unknown apps" for your file manager or browser when asked.
2. Open **Hub Alert** and go down the **Setup** list until every required item has a green tick:
   - **Notification access**: reads Secure Hub's alerts and clears them on Dismiss.
   - **Allow notifications** and **Full-screen alerts**: let the overlay open over the lock screen.
   - **Screen-off service** (Accessibility → Hub Alert → On): turns the screen off, and shows the pop-up above notification banners. Fingerprint and face unlock keep working.
   - Recommended: **Display over other apps** (a backup for the pop-up) and **No battery restrictions**.
3. On Android 13 and newer, if a toggle is greyed out or says "Restricted setting": open **App info → ⋮ (top right) → Allow restricted settings**, then try again. Android does this for any app installed from a file.
4. Tap **Show now** to see the pop-up, and **Test in 10 s** then lock the phone to see the lock screen alert. The version installed is shown at the bottom of the screen.

## How it works

| Part | What it does |
|---|---|
| `HubListenerService` | Notification listener. Reads Secure Hub's notifications (title, text, big picture or large icon), checks the keywords, and clears them on Dismiss. |
| `AlertController` | Opens the overlay over the lock screen through a full-screen-intent notification. If that's blocked it starts the overlay directly. |
| `AlertActivity` | The overlay: photo, countdown, sound, Dismiss. Shown over the lock screen without unlocking. |
| `PopupAlert` | The pop-up while the phone is unlocked: a window shown through `ScreenOffService` (so it is above notification banners) that doesn't take focus, or a "Display over other apps" window as a backup. Finds the camera hole from Android's display-cutout outline (with the OnePlus Nord CE 2 Lite 5G's measured hole as a backup when a phone gives only the box around it) and springs the card out of it and back. The window you see never moves and takes no touches; an invisible window exactly over the card takes the card's touches, so touches around it still reach the app below. |
| `ScreenOffService` | Accessibility service that runs "lock screen" (the same as pressing power) and holds the pop-up's window. It reads nothing. |
| Sleep mode | Checked first thing when a Secure Hub notification arrives. Inside the window the app stops there: nothing is read, logged or shown. The app has no timers or background polling, so while it sleeps it uses essentially no battery. |
| `AdminReceiver` | Optional backup way to turn the screen off (device admin). Can make the next unlock ask for your PIN. |

With the Screen-off service on, the pop-up also shows over Android's Settings app and apps that hide other apps' pop-ups (some banking apps). With only the "Display over other apps" backup, Android hides it there and you get Secure Hub's normal notification.

The **Recent Secure Hub notifications** list in the app shows each notification it saw, whether it had a photo, and whether it was shown. If an alert didn't appear, check this list first. You may need to change the keywords to match Secure Hub's wording.

## Build

Needs JDK 17+ and the Android SDK (platform 36).

```
./gradlew assembleRelease
# -> app/build/outputs/apk/release/app-release.apk
```

`./gradlew testDebugUnitTest` runs the tests and renders the screens to `app/build/screenshots/` with Robolectric, so you can check the UI without a phone.

The signing key is not in this repo. Put your own key at `keystore/hubalert.jks` so new builds install over the old app. Set its passwords with the Gradle properties `HUBALERT_STORE_PASSWORD`, `HUBALERT_KEY_ALIAS` and `HUBALERT_KEY_PASSWORD`. Without the key file, builds are signed with the standard debug key.

To make a key:

```
keytool -genkeypair -keystore keystore/hubalert.jks -alias hubalert -keyalg RSA -keysize 2048 -validity 10000
```
