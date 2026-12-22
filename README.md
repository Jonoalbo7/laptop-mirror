# Laptop Mirror

**Teach or present from anywhere in the room.** Laptop Mirror puts your Windows laptop's screen on an Android
tablet you can carry. Tap and swipe to run the laptop, then draw on whatever is showing. Your class or audience
sees the ink too, because it is drawn on the laptop's own screen.

![A tablet and a larger screen show the same lesson with the same pen marks](docs/images/hero.jpg)

No special whiteboard file, no importing slides. It works over whatever is on the laptop: slides, a web page, a PDF, a video.

## Why
Standing at the laptop keeps you at the front. With the lesson in your hand you can:

- walk to the back row and keep teaching from there
- circle the exact word a student is asking about
- hand over the tablet so a student can show their thinking
- save the marked-up screen and paste it into your notes or class page

## What it does
- **Mirrors and controls the laptop.** Full screen, real multi-touch: tap, scroll, pinch, drag.
- **One floating bubble for ink.** Tap to draw. Tap again to clear the ink and go back to controlling the laptop.
- **Three pens, three highlighters, an eraser, clear all and a screenshot button.** Nothing else to learn.
- **Screenshots with the ink included** go straight to the laptop's desktop and clipboard.
- **The tablet's volume buttons change the laptop's volume,** and the tablet itself stays silent.
- **Opens straight into the laptop** after a one-time pairing.

![Circling a word, highlighting another, changing pens and taking a screenshot](docs/images/demo.gif)

## Using the bubble
| Do this | And this happens |
|---|---|
| **Tap** | The red pen is ready. Touches only draw; they don't reach the laptop's windows. |
| **Tap again** | Ink clears and touch controls the laptop again. |
| **Hold** | The tools fan out. Slide onto one and let go, or tap it. |
| **Hold a pen or highlighter** | Change its size and opacity, with a life-size preview. It remembers. |
| **Drag** | Move the bubble up, down, or to the other side. |

<img src="docs/images/tools.png" width="380" alt="The tools fanned out around the bubble"> <img src="docs/images/options.png" width="380" alt="Size and opacity sliders for a highlighter">

A stylus works too: it takes over from a resting palm, and its eraser end erases.

## What you need
- A **Windows 10 or 11 laptop** you are allowed to install software on. On a work or school laptop, **ask IT first**.
- An **Android tablet**, Android 8 or newer recommended. iPads are not supported.
- A connection between them, either:
  - **[Tailscale](https://tailscale.com) on both (recommended).** Encrypted, and the two can be on different networks.
  - **The same Wi-Fi,** such as home Wi-Fi or a phone hotspot. Many school networks stop devices seeing each other, so this may not work there.

The laptop shows its picture on the projector, TV or casting app however you normally do it.

## Set up (about 10 minutes, once)
**1. On the laptop**
1. Download `laptop-mirror-windows.zip` from the [latest release](../../releases/latest). Right-click it and choose **Extract All**.
2. Double-click **Set up Laptop Mirror**. It installs [Sunshine](https://github.com/LizardByte/Sunshine), the open-source
   program that sends the screen, plus two small helpers for ink and volume. Windows asks for admin permission for Sunshine.
   If SmartScreen appears, choose **More info**, then **Run anyway**. The script is plain text, so you can read it first.
3. Leave the window open. It shows the **address to type on the tablet**.

**2. On the tablet**
1. Download `laptop-mirror-<version>.apk` from the [latest release](../../releases/latest) and open it. Allow the install if Android asks.
2. Open **Laptop Mirror** and type the address, or tap your laptop if it is listed. It shows a 4-digit PIN.

**3. Pair them**
1. On the laptop, in the Sunshine page that opened, create a username and password.
   The certificate warning is expected, because the page lives on your own laptop.
2. Open the **PIN** tab, type the PIN and press **Send**.

From now on, open the app and you are in. If the volume buttons change the tablet instead of the laptop, see [Troubleshooting](docs/troubleshooting.md).

## Good to know
- **Whoever holds the tablet controls the laptop.** Use a screen lock, and close the app before you hand the tablet to someone you don't want on your laptop.
- **Sharing in a video call?** Share the whole screen. Sharing one window leaves the ink out.
- **An amber dot on the bubble** means the ink is only on the tablet, because the laptop's ink helper isn't answering.
- The app talks only to your laptop. No accounts, ads or analytics. See [Privacy](PRIVACY.md) and [Security](SECURITY.md).

## What has been tested
Version 1.0.0 is a first release, so expect rough edges.

| | |
|---|---|
| In real use | Surface Pro X (Android 17, Googlebook OS) with a Windows laptop over Tailscale: mirror, touch, ink, screenshots, volume |
| Automatic check | The ink helper draws a line and takes a screenshot on real Windows for every change |
| Emulator, Android 15 | First run, finding the laptop, pairing, every ink tool, laptop screens of a different shape |
| **Not tested yet** | Other tablets and styluses, casting apps, the full laptop setup on a brand-new PC, a same-Wi-Fi connection between real devices |

If you try it on something else, please [say how it went](../../issues).

## Uninstall
Tablet: uninstall the app. Laptop: in the extracted folder, open PowerShell and run
`powershell -ExecutionPolicy Bypass -File .\setup-laptop.ps1 -Uninstall`, then remove Sunshine in Settings > Apps.

## For developers
- [How it works](docs/how-it-works.md): the ink link, protocol and what differs from Moonlight
- [Contributing](CONTRIBUTING.md): building and testing
- [Changelog](CHANGELOG.md)

## Credits and licence
The tablet app is a modified version of [Moonlight for Android](https://github.com/moonlight-stream/moonlight-android) by
Cameron Gutman and contributors, and their full history is kept in this repository. The laptop side relies on
[Sunshine](https://github.com/LizardByte/Sunshine) by LizardByte. This project is not affiliated with or endorsed by either.

Licensed under the [GNU GPL v3](LICENSE.txt), like Moonlight. Other credits are in [NOTICE](NOTICE.md).
