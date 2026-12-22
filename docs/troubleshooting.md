# Troubleshooting

**The tablet can't reach the laptop.** Check the laptop is awake and Sunshine is running. With Tailscale, check it is
connected on both. On the same Wi-Fi, run setup with the local network allowed:
`powershell -ExecutionPolicy Bypass -File .\setup-laptop.ps1 -LocalNetwork`. Some school networks block devices from
seeing each other; use Tailscale or a phone hotspot there.

**Amber dot on the bubble, or no screenshot.** The ink helper isn't answering. Run **Set up Laptop Mirror** again to
restart it. Its log is `%LOCALAPPDATA%\LaptopMirror\mirror-ink.log`.

**The volume buttons change the tablet.** Some tablets, such as those with Googlebook OS, never pass volume buttons to
apps. Turn on **Settings > Accessibility > Laptop Mirror volume buttons**. If it is greyed out, open the app's info page,
tap the three dots, choose **Allow restricted settings**, and try again. The service only handles those two buttons, only
while the mirror is on screen, and can't read the screen.

**Black bars around the picture.** Close the app and open it again. It learns the laptop's screen shape the first time
the bubble connects. If you chose a resolution yourself, it is left alone: long-press the icon, then **Stream settings**.

**The picture looks slightly stretched.** It fills the tablet by default. To keep the laptop's exact shape, turn off
**Stretch video to full-screen** in **Stream settings**.

**Touch acts like a mouse.** Turn on **Native touch** in **Stream settings**.

**I need the keyboard.** Tap quickly with three fingers.

**The laptop moved to a new address.** When the app can't connect, tap **Laptop address**.
