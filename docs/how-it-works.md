# How it works

```mermaid
flowchart LR
  subgraph Tablet
    A[Laptop Mirror app]
  end
  subgraph Windows laptop
    S[Sunshine]
    I[Ink helper]
    V[Volume helper]
    D[(Screen)]
  end
  S -- video --> A
  A -- touch and keys --> S
  A <-- ink, screenshot --> I
  S -- F23 / F24 --> V
  I -- draws on --> D
  D -- captured by --> S
  D --> P[Projector or casting app]
```

## Why the laptop draws the ink
The ink has to be on the laptop's screen for a projector to show it. The ink helper draws it in a see-through,
click-through window above everything else, and it comes back to the tablet in the mirrored picture.

Waiting for that round trip would make the pen feel slow. So the tablet draws the newest fraction of a second itself and
drops each piece once the picture contains it. That keeps the line under your finger without painting see-through
colours twice. If the link drops, the tablet shows all the ink and resends it when the helper is back.

## The ink link
The laptop opens no port for ink. The app types an *invitation* through the paired, encrypted Sunshine connection, and the
helper dials out to the tablet:

`F21`, then 40 octal digits typed as `F13` to `F20`, then `F22`. They encode 15 bytes: the tablet's IPv4 address (4),
port (2), a random secret for this session (8) and a checksum (1).

The helper only dials Tailscale (`100.64.0.0/10`) or private (`10/8`, `172.16/12`, `192.168/16`) addresses. The app only
accepts a connection that presents the secret. It doesn't type invitations when a mirror starts until the helper has
answered once, so a laptop without the helper isn't sent stray keys.

Messages are single text lines. Points are fractions of the laptop's screen, 0 to 65535.

| Tablet to laptop | |
|---|---|
| `M 0` / `M 1` | annotating off / on |
| `B id argb width flat x y ...` | begin a stroke; width is in millionths of the screen height |
| `P id x y ...` | add points |
| `R id` | remove a stroke (the eraser sends the remaining pieces as new strokes) |
| `C` | clear |
| `S` | screenshot |
| `K t` | ping, echoed back |

| Laptop to tablet | |
|---|---|
| `T secret` | first line |
| `H width height dpi` | the laptop's screen |
| `SOK` / `SERR reason` | screenshot result |

## What differs from Moonlight
- Opens straight into the laptop's desktop (`MirrorLauncher`), with a first-run screen. Moonlight's normal computer list
  is still there: long-press the icon and choose **Computers**.
- Touch is sent as real Windows touch. Stock Moonlight turns it into mouse clicks.
- The stream takes the shape of the laptop's screen once the helper has reported it, and fills the tablet.
- Volume buttons are sent as `F24` / `F23`, which the volume helper turns into Windows volume up and down.
- No sound on the tablet.
- The automatic public-address lookup and connection test are removed, so the app contacts only the laptop.
- The annotation layer, in [`com/limelight/ink`](../app/src/main/java/com/limelight/ink).

## Files on the laptop
[`laptop/setup-laptop.ps1`](../laptop/setup-laptop.ps1) contains both helpers and writes them to
`%LOCALAPPDATA%\LaptopMirror`, with shortcuts in the Startup folder. They are PowerShell scripts with embedded C#, so there
is no unsigned program to trust and you can read exactly what runs.
