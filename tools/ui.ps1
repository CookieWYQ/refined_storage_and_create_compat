# UI 自动化小工具 v2（无第三方依赖）
# 用法:
#   powershell -NoProfile -File tools\ui.ps1 -action shot -path out.png
#   powershell -NoProfile -File tools\ui.ps1 -action focus
#   powershell -NoProfile -File tools\ui.ps1 -action nav   -text "https://..." -wait 4000
#   powershell -NoProfile -File tools\ui.ps1 -action keys  -text "^t"
#   powershell -NoProfile -File tools\ui.ps1 -action paste -text "中文/URL"
#   powershell -NoProfile -File tools\ui.ps1 -action click -x 100 -y 200
#   powershell -NoProfile -File tools\ui.ps1 -action titles
# 说明: 所有会打字的动作都会先确认前台窗口是目标窗口，否则拒绝执行（防止误输入到 DSH 聊天框）。
param(
  [Parameter(Mandatory=$true)][string]$action,
  [string]$text = "",
  [string]$path = "",
  [int]$x = -1,
  [int]$y = -1,
  [int]$wait = 800,
  [string]$titleLike = "Chrome"
)

Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
Add-Type @"
using System;
using System.Runtime.InteropServices;
using System.Text;
public class W32 {
  [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h);
  [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int cmd);
  [DllImport("user32.dll")] public static extern bool SetCursorPos(int x, int y);
  [DllImport("user32.dll")] public static extern void mouse_event(uint f, uint dx, uint dy, uint d, IntPtr e);
  [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
  [DllImport("user32.dll")] public static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h, out RECT r);
  [DllImport("user32.dll")] public static extern bool EnumWindows(EnumProc cb, IntPtr l);
  [DllImport("user32.dll")] public static extern bool AttachThreadInput(uint idAttach, uint idAttachTo, bool fAttach);
  [DllImport("user32.dll")] public static extern bool BringWindowToTop(IntPtr h);
  [DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int cx, int cy, uint flags);
  [DllImport("kernel32.dll")] public static extern uint GetCurrentThreadId();
  [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
  public delegate bool EnumProc(IntPtr h, IntPtr l);
  [StructLayout(LayoutKind.Sequential)] public struct RECT { public int Left, Top, Right, Bottom; }
}
"@

$TOPMOST = [IntPtr](-1)
$NOTOPMOST = [IntPtr](-2)
$SWP_NOMOVE = 0x0002; $SWP_NOSIZE = 0x0001; $SWP_SHOWWINDOW = 0x0040

function Get-Wins {
  $list = New-Object System.Collections.ArrayList
  $cb = [W32+EnumProc]{
    param($h, $l)
    if ([W32]::IsWindowVisible($h)) {
      $sb = New-Object System.Text.StringBuilder 512
      [void][W32]::GetWindowText($h, $sb, 512)
      $t = $sb.ToString()
      if ($t.Length -gt 0) {
        $r = New-Object W32+RECT
        [void][W32]::GetWindowRect($h, [ref]$r)
        [void]$list.Add([pscustomobject]@{H=$h; Title=$t; L=$r.Left; T=$r.Top; R=$r.Right; B=$r.Bottom})
      }
    }
    return $true
  }
  [void][W32]::EnumWindows($cb, [IntPtr]::Zero)
  return $list
}

function Get-FgTitle {
  $h = [W32]::GetForegroundWindow()
  $sb = New-Object System.Text.StringBuilder 512
  [void][W32]::GetWindowText($h, $sb, 512)
  return $sb.ToString()
}

function Focus-Target {
  $wins = Get-Wins | Where-Object { $_.Title -like "*$titleLike*" } | Sort-Object { $_.R - $_.L } -Descending
  if (-not $wins) { Write-Output "NO_WINDOW"; return $null }
  $w = $wins[0]
  [void][W32]::ShowWindow($w.H, 9)        # SW_RESTORE
  Start-Sleep -Milliseconds 200
  [void][W32]::BringWindowToTop($w.H)
  [void][W32]::SetWindowPos($w.H, $TOPMOST, 0, 0, 0, 0, $SWP_NOMOVE -bor $SWP_NOSIZE -bor $SWP_SHOWWINDOW)
  $pid0 = [uint32]0
  $fgThread = [W32]::GetWindowThreadProcessId([W32]::GetForegroundWindow(), [ref]$pid0)
  $my = [W32]::GetCurrentThreadId()
  [void][W32]::AttachThreadInput($my, $fgThread, $true)
  [void][W32]::SetForegroundWindow($w.H)
  Start-Sleep -Milliseconds 120
  [void][W32]::AttachThreadInput($my, $fgThread, $false)
  $now = ""
  for ($i = 0; $i -lt 5; $i++) {
    [void][W32]::BringWindowToTop($w.H)
    [void][W32]::SetForegroundWindow($w.H)
    Start-Sleep -Milliseconds 350
    $now = Get-FgTitle
    if ($now -like "*$titleLike*") { break }
  }
  return [pscustomobject]@{Win=$w; Fg=$now; Ok=($now -like "*$titleLike*")}
}

function Shot([string]$p) {
  $b = [System.Windows.Forms.SystemInformation]::VirtualScreen
  $bmp = New-Object System.Drawing.Bitmap $b.Width, $b.Height
  $g = [System.Drawing.Graphics]::FromImage($bmp)
  $g.CopyFromScreen($b.Left, $b.Top, 0, 0, $bmp.Size)
  $bmp.Save($p, [System.Drawing.Imaging.ImageFormat]::Png)
  $g.Dispose(); $bmp.Dispose()
  Write-Output "SHOT $p"
}

switch ($action) {
  "titles" {
    Get-Wins | ForEach-Object { "H=$($_.H) L=$($_.L) T=$($_.T) R=$($_.R) B=$($_.B) :: $($_.Title)" }
    break
  }
  "fg" { Write-Output ("FG: " + (Get-FgTitle)); break }
  "focus" {
    $r = Focus-Target
    if ($r) { "FOCUSED ok=$($r.Ok) fg=$($r.Fg)" } else { "FOCUS_FAILED" }
    break
  }
  "untop" {
    $wins = Get-Wins | Where-Object { $_.Title -like "*$titleLike*" }
    foreach ($w in $wins) { [void][W32]::SetWindowPos($w.H, $NOTOPMOST, 0, 0, 0, 0, $SWP_NOMOVE -bor $SWP_NOSIZE) }
    "UNTOPPED"; break
  }
  "min" {
    $wins = Get-Wins | Where-Object { $_.Title -like "*$titleLike*" }
    foreach ($w in $wins) { [void][W32]::ShowWindow($w.H, 6) }   # SW_MINIMIZE
    Start-Sleep -Milliseconds 500
    "MINIMIZED $($wins.Count)"
    break
  }
  "restore" {
    $wins = Get-Wins | Where-Object { $_.Title -like "*$titleLike*" }
    foreach ($w in $wins) { [void][W32]::ShowWindow($w.H, 9); [void][W32]::SetForegroundWindow($w.H) }
    Start-Sleep -Milliseconds 500
    "RESTORED $($wins.Count)"
    break
  }
  "max" {
    $r = Focus-Target
    if (-not $r) { "NO_WINDOW"; break }
    [void][W32]::ShowWindow($r.Win.H, 3)   # SW_MAXIMIZE
    Start-Sleep -Milliseconds 600
    "MAXIMIZED"
    break
  }
  "shot" { Shot $path; break }
  "nav" {
    $r = Focus-Target
    if (-not $r -or -not $r.Ok) { "FOCUS_FAILED nav aborted"; break }
    Set-Clipboard -Value $text
    Start-Sleep -Milliseconds 200
    [System.Windows.Forms.SendKeys]::SendWait("^l")
    Start-Sleep -Milliseconds 300
    [System.Windows.Forms.SendKeys]::SendWait("^v")
    Start-Sleep -Milliseconds 300
    [System.Windows.Forms.SendKeys]::SendWait("{ENTER}")
    Start-Sleep -Milliseconds $wait
    "NAV $text"
    break
  }
  "keys" {
    $r = Focus-Target
    if (-not $r -or -not $r.Ok) { "FOCUS_FAILED keys aborted"; break }
    [System.Windows.Forms.SendKeys]::SendWait($text)
    Start-Sleep -Milliseconds $wait
    "KEYS $text"
    break
  }
  "paste" {
    $r = Focus-Target
    if (-not $r -or -not $r.Ok) { "FOCUS_FAILED paste aborted"; break }
    Set-Clipboard -Value $text
    Start-Sleep -Milliseconds 200
    [System.Windows.Forms.SendKeys]::SendWait("^v")
    Start-Sleep -Milliseconds $wait
    "PASTED"
    break
  }
  "click" {
    [void][W32]::SetCursorPos($x, $y)
    Start-Sleep -Milliseconds 150
    [W32]::mouse_event(0x0002, 0, 0, 0, [IntPtr]::Zero)
    Start-Sleep -Milliseconds 60
    [W32]::mouse_event(0x0004, 0, 0, 0, [IntPtr]::Zero)
    Start-Sleep -Milliseconds $wait
    "CLICK $x,$y"
    break
  }
  "clip" { Write-Output "CLIP:"; Get-Clipboard -Raw; break }
  default { "UNKNOWN ACTION" }
}
