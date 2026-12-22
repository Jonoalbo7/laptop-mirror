# Runs the real ink helper from setup-laptop.ps1 on this Windows PC with a stand-in tablet: draws one line,
# takes one screenshot, and checks the line is in both the saved file and the clipboard image.
# Replaces the clipboard. Used by the automatic checks; run by hand with:
#   powershell -NoProfile -STA -ExecutionPolicy Bypass -File .\test-ink-helper.ps1
$ErrorActionPreference = 'Stop'
$setup = [IO.File]::ReadAllText((Join-Path $PSScriptRoot 'setup-laptop.ps1'))
$errors = $null
[void][Management.Automation.Language.Parser]::ParseInput($setup, [ref]$null, [ref]$errors)
if ($errors) { $errors; throw 'setup-laptop.ps1 does not parse' }
$sources = [regex]::Matches($setup, '(?s)\$src = @"\r?\n(.*?)\r?\n"@') | ForEach-Object { $_.Groups[1].Value }
if (@($sources).Count -ne 2) { throw 'expected the volume and ink helpers' }
Add-Type -TypeDefinition $sources[0]
Write-Host 'ok   volume helper compiles'

$test = @'
public static class InkTest {
    static System.Collections.Generic.List<string> replies = new System.Collections.Generic.List<string>();
    public static string[] Run(string log) {
        InkWindow.LogPath = log;
        System.Net.Sockets.TcpListener tablet = new System.Net.Sockets.TcpListener(System.Net.IPAddress.Loopback, 0);
        tablet.Start();
        InkWindow w = new InkWindow();
        if (!w.Start()) return new string[] { "could not start: F13-F22 are taken" };
        InkClient c = new InkClient(w, (System.Net.IPEndPoint)tablet.LocalEndpoint, "T test");
        typeof(InkWindow).GetField("client", System.Reflection.BindingFlags.NonPublic | System.Reflection.BindingFlags.Instance).SetValue(w, c);
        c.Start();
        System.Threading.Thread t = new System.Threading.Thread(delegate() {
            try {
                System.Net.Sockets.TcpClient k = tablet.AcceptTcpClient();
                k.ReceiveTimeout = 20000;
                System.Net.Sockets.NetworkStream s = k.GetStream();
                Say(s, "M 1\nB 1 ffff0000 40000 0 10000 32768\nP 1 30000 32768 55000 32768\n");
                System.Threading.Thread.Sleep(2500);
                Say(s, "S\n");
                System.IO.StreamReader r = new System.IO.StreamReader(s);
                for (string line; (line = r.ReadLine()) != null; ) { replies.Add(line); if (line.StartsWith("S")) break; }
            } catch (System.Exception e) { replies.Add("error " + e.Message); }
            w.Dispatcher.InvokeShutdown();
        });
        t.IsBackground = true; t.Start();
        System.Windows.Threading.Dispatcher.Run();
        return replies.ToArray();
    }
    static void Say(System.IO.Stream s, string text) { byte[] b = System.Text.Encoding.ASCII.GetBytes(text); s.Write(b, 0, b.Length); }
}
'@
Add-Type -TypeDefinition ($sources[1] + "`n" + $test) -ReferencedAssemblies PresentationCore, PresentationFramework, WindowsBase,
    System.Xaml, System.Drawing, System.Windows.Forms
Write-Host 'ok   ink helper compiles'

foreach ($case in @(100, 64, $true), @(100, 127, $true), @(100, 128, $false), @(100, 63, $false), @(10, 0, $true), @(192, 168, $true),
        @(172, 16, $true), @(172, 32, $false), @(8, 8, $false)) {
    if ([InkWindow]::IsPrivate($case[0], $case[1]) -ne $case[2]) { throw "wrong answer for $($case[0]).$($case[1]).x.x" }
}
Write-Host 'ok   only dials Tailscale and private addresses'

$desktop = [Environment]::GetFolderPath('DesktopDirectory')
$before = @(Get-ChildItem $desktop -Filter 'Screenshot *.png' | ForEach-Object FullName)
$log = Join-Path $env:TEMP 'mirror-ink-test.log'
Remove-Item $log -ErrorAction SilentlyContinue
[LaptopMirrorInk]::UseRealPixels()
$replies = [InkTest]::Run($log)
$replies | ForEach-Object { Write-Host "     tablet got: $_" }
if ($replies -notcontains 'SOK') { if (Test-Path $log) { Get-Content $log }; throw 'the screenshot failed' }

$file = @(Get-ChildItem $desktop -Filter 'Screenshot *.png' | Where-Object { $before -notcontains $_.FullName })
if ($file.Count -ne 1) { throw 'no new screenshot on the desktop' }
function Test-Line($image, $where) {
    $p = $image.GetPixel([int]($image.Width / 2), [int]($image.Height / 2))
    if ($p.R -lt 240 -or $p.G -gt 20 -or $p.B -gt 20) { throw "the red line is missing from the $where (found $p)" }
    Write-Host "ok   $where has the ink ($($image.Width)x$($image.Height))"
}
$saved = New-Object Drawing.Bitmap $file[0].FullName
Test-Line $saved 'file on the desktop'
$saved.Dispose()
Remove-Item -LiteralPath $file[0].FullName
$clip = [Windows.Forms.Clipboard]::GetImage()
if (-not $clip) { throw 'no image on the clipboard' }
Test-Line $clip 'clipboard image'
Write-Host 'All passed.'
exit 0
