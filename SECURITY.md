# Security

**A paired tablet has full control of the laptop.** Treat it like the laptop: use a screen lock, and if it is lost, open
Sunshine on the laptop (`https://localhost:47990`) and unpair it.

- The picture, touch and keys use Sunshine's paired connection.
- Setup allows streaming in only from Tailscale addresses, unless you choose `-LocalNetwork`. Sunshine's settings page
  is limited to the laptop itself. If Sunshine was already running, setup leaves its settings and firewall rules alone.
- Setup installs Sunshine from winget, or from Sunshine's own GitHub release if winget isn't available.
- The ink link opens no port on the laptop and needs a one-session secret sent through the paired connection.
- **The ink link has no encryption of its own.** Over Tailscale it is encrypted by Tailscale. On plain Wi-Fi, someone able to
  intercept your traffic could read or add ink, or trigger a screenshot that stays on your laptop. They couldn't control the
  laptop through it. Prefer Tailscale on shared networks.

To report a security problem, please use **Report a vulnerability** on the repository's Security tab, not a public issue.
