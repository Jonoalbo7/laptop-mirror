# Laptop Mirror - laptop side. Lets the Laptop Mirror app on an Android tablet show, control and draw on
# this Windows laptop. Easiest way to run it: double-click "Set up Laptop Mirror.cmd" next to this file.
#
# What it does:
#  1. Installs Sunshine (open-source screen streaming host), if it isn't running already. Needs admin.
#  2. Adds a tiny hidden helper that turns the tablet's volume buttons into Windows volume up / down.
#  3. Adds a second hidden helper that draws the tablet's annotations on this screen, so a projector or
#     casting app shows them too, and saves its screenshots to this laptop's desktop and clipboard.
#
# Safe to run again. In normal Windows PowerShell:
#   powershell -NoProfile -ExecutionPolicy Bypass -File .\setup-laptop.ps1
# Options:
#   -LocalNetwork  also accept tablets on the same Wi-Fi (default: only over Tailscale)
#   -Sunshine      redo the Sunshine part even if it is already running
#   -Uninstall     remove the two helpers (Sunshine is removed in Settings > Apps)
param([switch]$LocalNetwork, [switch]$Sunshine, [switch]$Uninstall, [switch]$AdminPart)

$ErrorActionPreference = 'Stop'
$PsExe = Join-Path $env:WINDIR 'System32\WindowsPowerShell\v1.0\powershell.exe'

function Test-Admin {
    $id = [Security.Principal.WindowsIdentity]::GetCurrent()
    (New-Object Security.Principal.WindowsPrincipal $id).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
}

# ---------------------------------------------------------------------------------------------
# Admin part: install + configure Sunshine (runs elevated)
# ---------------------------------------------------------------------------------------------
if ($AdminPart) {
    try {
        $SunDir = Join-Path $env:ProgramFiles 'Sunshine'
        if (-not (Test-Path (Join-Path $SunDir 'sunshine.exe'))) {
            Write-Host 'Installing Sunshine...' -ForegroundColor Cyan
            $done = $false
            if (Get-Command winget -ErrorAction SilentlyContinue) {
                winget install --id LizardByte.Sunshine -e --silent --accept-source-agreements --accept-package-agreements
                $done = Test-Path (Join-Path $SunDir 'sunshine.exe')
            }
            if (-not $done) {
                $arch = if ($env:PROCESSOR_ARCHITECTURE -eq 'ARM64') { 'ARM64' } else { 'AMD64' }
                $msi = Join-Path $env:TEMP "Sunshine-Windows-$arch-installer.msi"
                [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
                Invoke-WebRequest -UseBasicParsing -OutFile $msi `
                    -Uri "https://github.com/LizardByte/Sunshine/releases/latest/download/Sunshine-Windows-$arch-installer.msi"
                $p = Start-Process msiexec.exe -Wait -PassThru -ArgumentList "/i `"$msi`" /qn /norestart"
                if ($p.ExitCode -ne 0 -and $p.ExitCode -ne 3010) { throw "Sunshine installer failed (code $($p.ExitCode))" }
            }
            if (-not (Test-Path (Join-Path $SunDir 'sunshine.exe'))) { throw 'Sunshine did not install.' }
        } else {
            Write-Host 'Sunshine is already installed.' -ForegroundColor Cyan
        }

        # Config: a friendly name, and the Sunshine web page only from this laptop itself.
        $Conf = Join-Path $SunDir 'config\sunshine.conf'
        New-Item -ItemType Directory -Force -Path (Split-Path $Conf) | Out-Null
        $lines = @()
        if (Test-Path $Conf) { $lines = @(Get-Content $Conf) }
        $want = [ordered]@{ 'sunshine_name' = $env:COMPUTERNAME; 'origin_web_ui_allowed' = 'pc' }
        foreach ($k in $want.Keys) {
            $lines = @($lines | Where-Object { $_ -notmatch "^\s*$k\s*=" })
            $lines += "$k = $($want[$k])"
        }
        Set-Content -Path $Conf -Value $lines -Encoding ASCII

        # Only accept streaming over Tailscale (100.64.0.0/10), plus this Wi-Fi network if asked to.
        $from = @('100.64.0.0/10')
        if ($LocalNetwork) { $from += 'LocalSubnet' }
        $rules = Get-NetFirewallApplicationFilter -ErrorAction SilentlyContinue |
            Where-Object { $_.Program -like '*\Sunshine\sunshine.exe' } | Get-NetFirewallRule
        if (-not $rules) {
            New-NetFirewallRule -DisplayName 'Sunshine (Laptop Mirror)' -Direction Inbound `
                -Program (Join-Path $SunDir 'sunshine.exe') -Action Allow -Profile Any `
                -RemoteAddress $from | Out-Null
        } else {
            $rules | Where-Object { $_.Direction -eq 'Inbound' } |
                Set-NetFirewallRule -RemoteAddress $from
        }

        $svc = Get-Service -ErrorAction SilentlyContinue | Where-Object { $_.Name -like '*sunshine*' } | Select-Object -First 1
        if ($svc) {
            Set-Service -Name $svc.Name -StartupType Automatic
            Restart-Service -Name $svc.Name -Force
            Write-Host "Sunshine service '$($svc.Name)' is running." -ForegroundColor Green
        } else {
            Write-Host 'Sunshine service not found; starting sunshine.exe directly.' -ForegroundColor Yellow
            Start-Process -FilePath (Join-Path $SunDir 'sunshine.exe') -WorkingDirectory $SunDir
        }
        exit 0
    } catch {
        Write-Host "Sunshine setup failed: $_" -ForegroundColor Red
        Read-Host 'Press Enter to close'
        exit 1
    }
}

# ---------------------------------------------------------------------------------------------
# User part: volume and ink helpers, started hidden at sign-in
# ---------------------------------------------------------------------------------------------
$Dir = Join-Path $env:LOCALAPPDATA 'LaptopMirror'

function Stop-Helper([string]$File) {
    Get-CimInstance Win32_Process -Filter "Name='powershell.exe'" |
        Where-Object { $_.CommandLine -like "*LaptopMirror\$File*" } |
        ForEach-Object { Stop-Process -Id $_.ProcessId -Force }
}

if ($Uninstall) {
    $startup = [Environment]::GetFolderPath('Startup')
    foreach ($h in @('mirror-volume.ps1', 'LaptopMirrorVolume'), @('mirror-ink.ps1', 'LaptopMirrorInk')) {
        Stop-Helper $h[0]
        foreach ($f in (Join-Path $Dir $h[0]), (Join-Path $Dir ($h[0] -replace 'ps1$', 'log')),
                (Join-Path $startup "$($h[1]).lnk"), (Join-Path $startup "$($h[1]).cmd")) {
            Remove-Item -LiteralPath $f -Force -ErrorAction SilentlyContinue
        }
    }
    Write-Host 'Laptop Mirror helpers removed.' -ForegroundColor Green
    Write-Host 'To remove Sunshine too: Settings > Apps > Installed apps > Sunshine > Uninstall.'
    exit 0
}

# The addresses a tablet can use to reach this laptop
function Get-TailscaleAddress {
    Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
        Where-Object { $_.IPAddress -match '^100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.' } | Select-Object -First 1 -ExpandProperty IPAddress
}
function Get-WifiAddress {
    Get-NetIPConfiguration -ErrorAction SilentlyContinue | Where-Object { $_.IPv4DefaultGateway } |
        ForEach-Object { $_.IPv4Address.IPAddress } | Where-Object { $_ -notlike '100.*' } | Select-Object -First 1
}
$Running = Get-Service -ErrorAction SilentlyContinue | Where-Object { $_.Name -like '*sunshine*' -and $_.Status -eq 'Running' }
if (-not $LocalNetwork -and -not $Running -and -not (Get-TailscaleAddress)) {
    Write-Host 'Tailscale is not connected on this laptop.' -ForegroundColor Yellow
    Write-Host 'Tailscale (tailscale.com) is the safest choice: it encrypts everything'
    Write-Host 'and lets the tablet and laptop be on different networks.'
    Write-Host 'Without it, the tablet can only connect on the same Wi-Fi, for example at home or on a phone hotspot.'
    if ((Read-Host 'Use the same Wi-Fi instead? (y/n)') -notlike 'y*') {
        Write-Host 'Connect Tailscale on the laptop and the tablet, then run this again.'
        exit 1
    }
    $LocalNetwork = [switch]$true
}
New-Item -ItemType Directory -Force -Path $Dir | Out-Null
@'
# Laptop Mirror volume helper: F24 -> Windows volume up, F23 -> Windows volume down.
# The tablet app sends these keys through Sunshine when its volume buttons are pressed.
$src = @"
using System;
using System.Runtime.InteropServices;
public static class LaptopMirrorVolume {
    [StructLayout(LayoutKind.Sequential)]
    public struct MSG { public IntPtr hwnd; public uint message; public UIntPtr wParam; public IntPtr lParam; public uint time; public int x; public int y; }
    [DllImport("user32.dll", SetLastError = true)] static extern bool RegisterHotKey(IntPtr hWnd, int id, uint mods, uint vk);
    [DllImport("user32.dll")] static extern int GetMessage(out MSG msg, IntPtr hWnd, uint min, uint max);
    [DllImport("user32.dll")] static extern void keybd_event(byte vk, byte scan, uint flags, UIntPtr extra);
    const uint MOD_NOREPEAT = 0x4000, WM_HOTKEY = 0x0312, KEYUP = 0x2, EXTENDED = 0x1;
    const uint VK_F23 = 0x86, VK_F24 = 0x87;
    const byte VK_VOLUME_DOWN = 0xAE, VK_VOLUME_UP = 0xAF;
    public static int Run() {
        if (!RegisterHotKey(IntPtr.Zero, 1, MOD_NOREPEAT, VK_F24)) return Marshal.GetLastWin32Error();
        if (!RegisterHotKey(IntPtr.Zero, 2, MOD_NOREPEAT, VK_F23)) return Marshal.GetLastWin32Error();
        MSG m;
        while (GetMessage(out m, IntPtr.Zero, 0, 0) > 0) {
            if (m.message != WM_HOTKEY) continue;
            byte vk = m.wParam.ToUInt32() == 1 ? VK_VOLUME_UP : VK_VOLUME_DOWN;
            keybd_event(vk, 0, EXTENDED, UIntPtr.Zero);
            keybd_event(vk, 0, EXTENDED | KEYUP, UIntPtr.Zero);
        }
        return 0;
    }
}
"@
Add-Type -TypeDefinition $src
$log = Join-Path $PSScriptRoot 'mirror-volume.log'
while ($true) {
    $err = [LaptopMirrorVolume]::Run()
    # 1409 = F23/F24 already taken (normally another copy of this helper): nothing to do.
    if ($err -eq 1409) { "$(Get-Date -Format s) F23/F24 already registered by another program; exiting" | Add-Content $log; exit }
    "$(Get-Date -Format s) RegisterHotKey failed ($err), retrying" | Add-Content $log
    Start-Sleep -Seconds 30
}
'@ | Set-Content -Path (Join-Path $Dir 'mirror-volume.ps1') -Encoding UTF8

@'
# Laptop Mirror ink helper: draws the tablet's annotations on this screen and takes its screenshots.
# Runs hidden from sign-in. It opens no port: the tablet app types an invitation (F21, F13-F20 as
# digits, F22) through the paired Sunshine connection, and this helper then dials out to the tablet.
# It only ever dials Tailscale (100.64.0.0/10) or private home and office addresses, never the internet.
$ErrorActionPreference = 'Stop'
$src = @"
using System;
using System.Collections.Generic;
using System.Drawing.Imaging;
using System.Globalization;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Threading;

// One line of ink. Points are fractions of the screen; the tablet app draws the same curve.
public class InkStroke {
    public Color Color; public double Width; public bool Flat; public bool Dirty = true;
    public List<Point> Points = new List<Point>();
    public DrawingVisual Visual = new DrawingVisual();

    public void Render(double w, double h) {
        Dirty = false;
        using (DrawingContext dc = Visual.RenderOpen()) {
            if (Points.Count == 0) return;
            SolidColorBrush brush = new SolidColorBrush(Color); brush.Freeze();
            double width = Math.Max(1, Width * h);
            if (Points.Count == 1) {
                dc.DrawEllipse(brush, null, At(0, w, h), width / 2, width / 2);
                return;
            }
            Pen pen = new Pen(brush, width);
            pen.LineJoin = PenLineJoin.Round;
            pen.StartLineCap = pen.EndLineCap = Flat ? PenLineCap.Flat : PenLineCap.Round;
            pen.Freeze();
            StreamGeometry g = new StreamGeometry();
            using (StreamGeometryContext c = g.Open()) {
                c.BeginFigure(At(0, w, h), false, false);
                for (int i = 1; i < Points.Count - 1; i++) {
                    Point p = At(i, w, h), q = At(i + 1, w, h);
                    c.QuadraticBezierTo(p, new Point((p.X + q.X) / 2, (p.Y + q.Y) / 2), true, true);
                }
                c.LineTo(At(Points.Count - 1, w, h), true, true);
            }
            g.Freeze();
            dc.DrawGeometry(null, pen, g);
        }
    }
    Point At(int i, double w, double h) { return new Point(Points[i].X * w, Points[i].Y * h); }
}

public class InkSurface : FrameworkElement {
    public ContainerVisual Root = new ContainerVisual();
    public InkSurface() { AddVisualChild(Root); }
    protected override int VisualChildrenCount { get { return 1; } }
    protected override Visual GetVisualChild(int index) { return Root; }
}

// See-through, always on top, and never in the way: every click and touch passes straight through.
public class InkWindow : Window {
    const int GWL_EXSTYLE = -20, WM_HOTKEY = 0x0312, WM_DISPLAYCHANGE = 0x007E, WM_DPICHANGED = 0x02E0;
    const int EX_TRANSPARENT = 0x20, EX_TOOLWINDOW = 0x80, EX_LAYERED = 0x80000, EX_NOACTIVATE = 0x8000000;
    const uint MOD_NOREPEAT = 0x4000, SWP_NOACTIVATE = 0x10, SWP_NOSIZE = 1, SWP_NOMOVE = 2;
    static readonly IntPtr TOPMOST = new IntPtr(-1);
    [StructLayout(LayoutKind.Sequential)] struct RECT { public int L, T, R, B; }
    [StructLayout(LayoutKind.Sequential)] struct POINT { public int X, Y; }
    [StructLayout(LayoutKind.Sequential)] struct MONITORINFO { public int Size; public RECT Monitor, Work; public int Flags; }
    [DllImport("user32.dll")] static extern int GetWindowLong(IntPtr h, int i);
    [DllImport("user32.dll")] static extern int SetWindowLong(IntPtr h, int i, int v);
    [DllImport("user32.dll")] static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int w, int hh, uint f);
    [DllImport("user32.dll", SetLastError = true)] static extern bool RegisterHotKey(IntPtr h, int id, uint mods, uint vk);
    [DllImport("user32.dll")] static extern IntPtr MonitorFromPoint(POINT p, uint f);
    [DllImport("user32.dll", CharSet = CharSet.Auto)] static extern bool GetMonitorInfo(IntPtr m, ref MONITORINFO i);
    [DllImport("shcore.dll")] static extern int GetDpiForMonitor(IntPtr m, int type, out uint x, out uint y);

    public static string LogPath;
    InkSurface surface = new InkSurface();
    Dictionary<int, InkStroke> strokes = new Dictionary<int, InkStroke>();
    IntPtr hwnd; HwndSource source; DispatcherTimer tick;
    int sx, sy, sw = 1, sh = 1, dpi = 96;
    bool annotating;
    StringBuilder digits;
    InkClient client; DateTime lostAt = DateTime.MaxValue;

    public InkWindow() {
        Title = "Laptop Mirror ink";
        WindowStyle = WindowStyle.None; ResizeMode = ResizeMode.NoResize; AllowsTransparency = true;
        Background = null; ShowInTaskbar = false; ShowActivated = false; Topmost = true;
        IsHitTestVisible = false; Focusable = false;
        WindowStartupLocation = WindowStartupLocation.Manual; Left = 0; Top = 0; Width = 100; Height = 100;
        Content = surface;
    }

    public static void Log(string s) {
        try {
            if (File.Exists(LogPath) && new FileInfo(LogPath).Length > 200000) File.Delete(LogPath);
            File.AppendAllText(LogPath, DateTime.Now.ToString("s") + " " + s + Environment.NewLine);
        } catch (Exception) { }
    }

    // Sets up the hidden window and the invitation keys. False: another copy already has them.
    public bool Start() {
        hwnd = new WindowInteropHelper(this).EnsureHandle();
        SetWindowLong(hwnd, GWL_EXSTYLE, GetWindowLong(hwnd, GWL_EXSTYLE) | EX_TRANSPARENT | EX_TOOLWINDOW | EX_LAYERED | EX_NOACTIVATE);
        source = HwndSource.FromHwnd(hwnd);
        source.AddHook(WndProc);
        for (uint vk = 0x7C; vk <= 0x85; vk++) {   // F13..F22
            if (!RegisterHotKey(hwnd, (int)vk, MOD_NOREPEAT, vk)) {
                Log("F" + (vk - 0x7C + 13) + " is taken by another program (error " + Marshal.GetLastWin32Error() + ")");
                return false;
            }
        }
        Place();
        tick = new DispatcherTimer(DispatcherPriority.Background);
        tick.Interval = TimeSpan.FromMilliseconds(400);
        tick.Tick += delegate { Tick(); };
        tick.Start();
        return true;
    }

    void Tick() {
        if (IsVisible) SetWindowPos(hwnd, TOPMOST, 0, 0, 0, 0, SWP_NOSIZE | SWP_NOMOVE | SWP_NOACTIVATE);
        // Never leave ink behind when the tablet has gone
        if (client == null && lostAt != DateTime.MaxValue && (DateTime.UtcNow - lostAt).TotalSeconds > 1.5) {
            lostAt = DateTime.MaxValue; annotating = false; Clear(); UpdateVisibility();
        }
    }

    IntPtr WndProc(IntPtr h, int msg, IntPtr wp, IntPtr lp, ref bool handled) {
        if (msg == WM_HOTKEY) { handled = true; Key(wp.ToInt32()); }
        else if (msg == WM_DISPLAYCHANGE || msg == WM_DPICHANGED) {
            Dispatcher.BeginInvoke(DispatcherPriority.Background, new Action(delegate { Place(); SendScreen(); }));
        }
        return IntPtr.Zero;
    }

    void Place() {
        MONITORINFO mi = new MONITORINFO(); mi.Size = Marshal.SizeOf(typeof(MONITORINFO));
        IntPtr mon = MonitorFromPoint(new POINT(), 1);   // the primary screen, which Sunshine streams
        GetMonitorInfo(mon, ref mi);
        sx = mi.Monitor.L; sy = mi.Monitor.T; sw = mi.Monitor.R - sx; sh = mi.Monitor.B - sy;
        uint dx = 96, dy = 96;
        try { GetDpiForMonitor(mon, 0, out dx, out dy); } catch (Exception) { }
        dpi = (int)dx;
        SetWindowPos(hwnd, TOPMOST, sx, sy, sw, sh, SWP_NOACTIVATE);
        // Draw in real pixels whatever scaling WPF thinks applies
        surface.Root.Transform = new MatrixTransform(source.CompositionTarget.TransformFromDevice);
        foreach (InkStroke s in strokes.Values) s.Dirty = true;
        RenderDirty();
    }

    void UpdateVisibility() {
        bool want = annotating || strokes.Count > 0;
        if (want && !IsVisible) { Show(); Place(); }
        else if (!want && IsVisible) Hide();
    }

    // ---- invitation -------------------------------------------------------------------------
    void Key(int vk) {
        if (vk == 0x84) { digits = new StringBuilder(); return; }
        if (digits == null) return;
        if (vk != 0x85) { if (digits.Length < 64) digits.Append((char)('0' + vk - 0x7C)); return; }
        string d = digits.ToString(); digits = null;
        if (d.Length != 40) { Log("invitation incomplete (" + d.Length + " of 40)"); return; }
        byte[] m = new byte[15];
        for (int bit = 0; bit < 120; bit++)
            if ((((d[bit / 3] - '0') >> (2 - bit % 3)) & 1) == 1) m[bit / 8] |= (byte)(0x80 >> (bit % 8));
        int sum = 7;
        for (int i = 0; i < 14; i++) sum = (sum * 31 + m[i]) & 0xFF;
        if (sum != m[14]) { Log("invitation garbled"); return; }
        if (!IsPrivate(m[0], m[1])) { Log("invitation refused: not a Tailscale or private address"); return; }
        IPAddress ip = new IPAddress(new byte[] { m[0], m[1], m[2], m[3] });
        StringBuilder token = new StringBuilder("T ");
        for (int i = 6; i < 14; i++) token.Append(m[i].ToString("x2"));
        if (client != null) client.Close();
        client = new InkClient(this, new IPEndPoint(ip, m[4] * 256 + m[5]), token.ToString());
        client.Start();
    }

    // Tailscale 100.64/10, or a private network: 10/8, 172.16/12, 192.168/16
    public static bool IsPrivate(byte a, byte b) {
        return (a == 100 && (b & 0xC0) == 64) || a == 10 || (a == 172 && (b & 0xF0) == 16) || (a == 192 && b == 168);
    }

    // ---- from the connection (already on this window's thread) --------------------------------
    public void Connected(InkClient c) { if (c == client) { lostAt = DateTime.MaxValue; SendScreen(); Log("connected"); } }

    public void Disconnected(InkClient c, string why) {
        if (c != client) return;
        client = null; lostAt = DateTime.UtcNow;
        Log("disconnected: " + why);
    }

    void SendScreen() { if (client != null) client.Send("H " + sw + " " + sh + " " + dpi); }

    public void Apply(InkClient c, List<string> lines) {
        if (c != client) return;
        foreach (string line in lines) {
            try { Handle(line); }
            catch (Exception e) { Log("bad line: " + e.Message); }
        }
        UpdateVisibility();
        RenderDirty();
    }

    void Handle(string line) {
        string[] f = line.Split(' ');
        InkStroke s;
        switch (f[0]) {
            case "B":
                s = new InkStroke();
                uint argb = uint.Parse(f[2], NumberStyles.HexNumber, CultureInfo.InvariantCulture);
                s.Color = Color.FromArgb((byte)(argb >> 24), (byte)(argb >> 16), (byte)(argb >> 8), (byte)argb);
                s.Width = Num(f[3]) / 1e6; s.Flat = f[4] == "1";
                AddPoints(s, f, 5);
                Remove(Num(f[1]));
                strokes[Num(f[1])] = s; surface.Root.Children.Add(s.Visual);
                break;
            case "P":
                if (strokes.TryGetValue(Num(f[1]), out s)) AddPoints(s, f, 2);
                break;
            case "R": Remove(Num(f[1])); break;
            case "C": Clear(); break;
            case "M": annotating = f[1] == "1"; break;
            case "S": Screenshot(); break;
        }
    }

    static int Num(string s) { return int.Parse(s, CultureInfo.InvariantCulture); }

    static void AddPoints(InkStroke s, string[] f, int from) {
        for (int i = from; i + 1 < f.Length; i += 2) s.Points.Add(new Point(Num(f[i]) / 65535.0, Num(f[i + 1]) / 65535.0));
        s.Dirty = true;
    }

    void Remove(int id) {
        InkStroke s;
        if (strokes.TryGetValue(id, out s)) { surface.Root.Children.Remove(s.Visual); strokes.Remove(id); }
    }

    void Clear() { strokes.Clear(); surface.Root.Children.Clear(); }

    void RenderDirty() { foreach (InkStroke s in strokes.Values) if (s.Dirty) s.Render(sw, sh); }

    // ---- screenshot -------------------------------------------------------------------------
    [DllImport("user32.dll")] static extern IntPtr GetDC(IntPtr h);
    [DllImport("user32.dll")] static extern int ReleaseDC(IntPtr h, IntPtr dc);
    [DllImport("gdi32.dll", SetLastError = true)] static extern bool BitBlt(IntPtr to, int x, int y, int w, int h, IntPtr from, int fx, int fy, uint op);

    // Graphics.CopyFromScreen refuses SRCCOPY + CAPTUREBLT (see-through windows, such as the ink), so ask Windows directly
    public static void CopyScreen(System.Drawing.Graphics g, int x, int y, int w, int h) {
        IntPtr screen = GetDC(IntPtr.Zero), to = g.GetHdc();
        try { if (!BitBlt(to, 0, 0, w, h, screen, x, y, 0x40CC0020)) throw new System.ComponentModel.Win32Exception(); }
        finally { g.ReleaseHdc(to); ReleaseDC(IntPtr.Zero, screen); }
    }

    // Grabs the screen now, ink included, then saves in the background so drawing stays smooth
    void Screenshot() {
        InkClient to = client;
        System.Drawing.Bitmap bmp = new System.Drawing.Bitmap(sw, sh, System.Drawing.Imaging.PixelFormat.Format24bppRgb);
        try {
            using (System.Drawing.Graphics g = System.Drawing.Graphics.FromImage(bmp))
                CopyScreen(g, sx, sy, sw, sh);
        } catch (Exception e) {
            bmp.Dispose(); Log("screenshot: " + e.Message);
            if (to != null) to.Send("SERR Windows would not capture the screen");
            return;
        }
        Thread t = new Thread(delegate() { Save(bmp, to); });
        t.SetApartmentState(ApartmentState.STA);
        t.Start();
    }

    static void Save(System.Drawing.Bitmap bmp, InkClient to) {
        string error = null;
        using (bmp)
        using (MemoryStream png = new MemoryStream()) {
            bmp.Save(png, ImageFormat.Png);
            string baseName = "Screenshot " + DateTime.Now.ToString("yyyy-MM-dd HH.mm.ss", CultureInfo.InvariantCulture);
            try {
                string dir = Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory);
                string file = Path.Combine(dir, baseName + ".png");
                for (int i = 2; File.Exists(file); i++) file = Path.Combine(dir, baseName + " (" + i + ").png");
                File.WriteAllBytes(file, png.ToArray());
            } catch (Exception e) { error = "not saved to the desktop"; Log("save: " + e.Message); }
            try {
                System.Windows.Forms.DataObject data = new System.Windows.Forms.DataObject();
                data.SetData(System.Windows.Forms.DataFormats.Bitmap, true, bmp);
                data.SetData("PNG", false, png);
                System.Windows.Forms.Clipboard.SetDataObject(data, true, 15, 100);
            } catch (Exception e) {
                error = error == null ? "saved to the desktop, but not the clipboard" : "not saved to the desktop or clipboard";
                Log("clipboard: " + e.Message);
            }
        }
        if (to != null) to.Send(error == null ? "SOK" : "SERR " + error);
    }
}

public class InkClient {
    InkWindow window; IPEndPoint address; string token;
    TcpClient tcp; NetworkStream stream; object gate = new object(); volatile bool closed;

    public InkClient(InkWindow w, IPEndPoint a, string t) { window = w; address = a; token = t; }

    public void Start() { Thread t = new Thread(Run); t.IsBackground = true; t.Start(); }

    public void Close() { closed = true; try { if (tcp != null) tcp.Close(); } catch (Exception) { } }

    public void Send(string line) {
        byte[] b = Encoding.UTF8.GetBytes(line + "\n");
        try { lock (gate) { if (stream != null) stream.Write(b, 0, b.Length); } } catch (Exception) { }
    }

    void Run() {
        string why = "closed";
        try {
            tcp = new TcpClient(AddressFamily.InterNetwork);
            tcp.NoDelay = true; tcp.SendTimeout = 3000; tcp.ReceiveTimeout = 6000;
            if (!tcp.ConnectAsync(address.Address, address.Port).Wait(4000)) throw new Exception("the tablet did not answer");
            stream = tcp.GetStream();
            Send(token);
            window.Dispatcher.BeginInvoke(new Action(delegate { window.Connected(this); }));
            byte[] buf = new byte[65536];
            StringBuilder partial = new StringBuilder();
            while (!closed) {
                int n = stream.Read(buf, 0, buf.Length);
                if (n <= 0) break;
                List<string> lines = new List<string>();
                int from = 0;
                for (int i = 0; i < n; i++) {
                    if (buf[i] != (byte)'\n') continue;
                    partial.Append(Encoding.ASCII.GetString(buf, from, i - from));
                    string line = partial.ToString(); partial.Length = 0; from = i + 1;
                    if (line.StartsWith("K ")) Send(line); else if (line.Length > 0) lines.Add(line);
                }
                partial.Append(Encoding.ASCII.GetString(buf, from, n - from));
                if (partial.Length > 4000000) throw new Exception("line too long");
                if (lines.Count > 0)
                    window.Dispatcher.BeginInvoke(DispatcherPriority.Render, new Action(delegate { window.Apply(this, lines); }));
            }
        } catch (AggregateException e) { why = e.InnerException.Message; }
        catch (Exception e) { why = e.Message; }
        try { tcp.Close(); } catch (Exception) { }
        window.Dispatcher.BeginInvoke(new Action(delegate { window.Disconnected(this, why); }));
    }
}

public static class LaptopMirrorInk {
    [DllImport("user32.dll")] static extern bool SetProcessDpiAwarenessContext(IntPtr c);
    [DllImport("user32.dll")] static extern IntPtr SetThreadDpiAwarenessContext(IntPtr c);

    // Before any window exists: sizes and screenshots must be in real pixels
    public static void UseRealPixels() {
        try { SetProcessDpiAwarenessContext(new IntPtr(-4)); } catch (Exception) { }
    }

    public static int Run(string log) {
        InkWindow.LogPath = log;
        try { SetThreadDpiAwarenessContext(new IntPtr(-4)); } catch (Exception) { }
        InkWindow w = new InkWindow();
        if (!w.Start()) return 1;
        InkWindow.Log("ready");
        w.Dispatcher.UnhandledException += delegate(object s, DispatcherUnhandledExceptionEventArgs e) {
            InkWindow.Log("error: " + e.Exception); e.Handled = true;
        };
        Dispatcher.Run();
        return 0;
    }
}
"@
$log = Join-Path $PSScriptRoot 'mirror-ink.log'
try {
    Add-Type -TypeDefinition $src -ReferencedAssemblies PresentationCore, PresentationFramework, WindowsBase,
        System.Xaml, System.Drawing, System.Windows.Forms
    [LaptopMirrorInk]::UseRealPixels()
    exit [LaptopMirrorInk]::Run($log)
} catch {
    "$(Get-Date -Format s) could not start: $($_.Exception)" | Add-Content $log
    exit 2
}
'@ | Set-Content -Path (Join-Path $Dir 'mirror-ink.ps1') -Encoding UTF8

# (Re)start a helper and start it at every sign-in.
function Start-Helper([string]$File, [string]$Name) {
    $path = Join-Path $Dir $File
    Stop-Helper $File
    $startup = [Environment]::GetFolderPath('Startup')
    $psArgs = "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$path`""
    try {
        $lnk = (New-Object -ComObject WScript.Shell).CreateShortcut((Join-Path $startup "$Name.lnk"))
        $lnk.TargetPath = $PsExe; $lnk.Arguments = $psArgs; $lnk.WindowStyle = 7
        $lnk.Save()
    } catch {
        Set-Content -Path (Join-Path $startup "$Name.cmd") -Encoding ASCII `
            -Value "@start `"`" /min `"$PsExe`" $psArgs"
    }
    Start-Process -FilePath $PsExe -ArgumentList $psArgs -WindowStyle Hidden
}
Start-Helper 'mirror-volume.ps1' 'LaptopMirrorVolume'
Write-Host 'Volume helper installed and running.' -ForegroundColor Green

$InkLog = Join-Path $Dir 'mirror-ink.log'
Remove-Item $InkLog -ErrorAction SilentlyContinue
Start-Helper 'mirror-ink.ps1' 'LaptopMirrorInk'
$InkSays = ''
for ($i = 0; $i -lt 40 -and -not $InkSays; $i++) {
    Start-Sleep -Milliseconds 500
    if (Test-Path $InkLog) { $InkSays = [string](Get-Content $InkLog -TotalCount 1) }
}
if ($InkSays -like '* ready') {
    Write-Host 'Ink helper installed and running.' -ForegroundColor Green
} else {
    Write-Host "Ink helper did not start. It said: $InkSays" -ForegroundColor Red
    Write-Host "Full log: $InkLog"
}

# ---------------------------------------------------------------------------------------------
# Sunshine (needs admin)
# ---------------------------------------------------------------------------------------------
function Show-Address {
    $ts = Get-TailscaleAddress
    $wifi = Get-WifiAddress
    Write-Host ''
    if ($ts) { Write-Host "Address to type on the tablet: $ts  (Tailscale)" -ForegroundColor Cyan }
    if ($wifi -and ($LocalNetwork -or -not $ts)) { Write-Host "Address to type on the tablet: $wifi  (same Wi-Fi only)" -ForegroundColor Cyan }
}

if ($Running -and -not $Sunshine -and -not $LocalNetwork) {
    Write-Host 'Sunshine is already set up; left as it is.' -ForegroundColor Green
    Show-Address
    Write-Host 'Done. Open Laptop Mirror on the tablet.' -ForegroundColor Green
    exit 0
}
$Self = $MyInvocation.MyCommand.Path
$more = if ($LocalNetwork) { ' -LocalNetwork' } else { '' }
if (Test-Admin) {
    $extra = @(if ($LocalNetwork) { '-LocalNetwork' })
    & $PsExe -NoProfile -ExecutionPolicy Bypass -File $Self -AdminPart @extra
    $ok = ($LASTEXITCODE -eq 0)
} else {
    Write-Host 'Windows will ask for admin permission to set up Sunshine...' -ForegroundColor Cyan
    $p = Start-Process -FilePath $PsExe -Verb RunAs -Wait -PassThru `
        -ArgumentList "-NoProfile -ExecutionPolicy Bypass -File `"$Self`" -AdminPart$more"
    $ok = ($p.ExitCode -eq 0)
}
if (-not $ok) { throw 'Sunshine setup did not finish (see the admin window).' }

Write-Host ''
Write-Host 'Done. Pair the tablet once:' -ForegroundColor Green
Write-Host '  1. In the browser page that opens, create a Sunshine username and password (first time only).'
Write-Host '     The browser warns about the certificate because the page is on this laptop; continue anyway.'
Write-Host '  2. Open Laptop Mirror on the tablet and type the address below. It shows a 4-digit PIN.'
Write-Host '  3. In Sunshine, open the PIN tab, type that PIN, name it Tablet, and press Send.'
Write-Host 'After that, Laptop Mirror opens straight into this screen.'
Show-Address
Start-Sleep -Seconds 3
Start-Process 'https://localhost:47990/pin'
