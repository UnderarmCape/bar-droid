# Does a mouse the game holds (MouseHold, MouseSpeed) go as far as Android's own pointer? On the dev phone, without BAR: a
# small app of its own (tools/mouse-feel) says where Android's free pointer went and how far the held one goes by
# MouseSpeed, for the same movements of a virtual mouse (Android's uinput): slow to fast, a flick that speeds up and
# slows down, sideways and up, 125 and 250 reports a second, the wheel turned slowly and fast. Each there and back, both
# ways; PASS within 3 % (2027-01-01 on Android 17: within 0.5 %). No click,
# nothing of BAR's touched; the small app is taken off the phone again. ~1 min.
#   powershell -ExecutionPolicy Bypass -File tools\mouse-feel-test.ps1 [-Speed -7..7] [-Only fast] [-Times 8]   (-Speed: Android's pointer speed for the
#     run, put back; -Only: the movements with this in their name; -Times: there and back so often)
param([int]$Speed = 99, [string]$Only = "", [int]$Times = 1)
$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "toolchain.ps1")
$env:USERPROFILE = Join-Path $TC "home"; $env:ANDROID_USER_HOME = Join-Path $env:USERPROFILE ".android"
$adb = Join-Path $TC "android-sdk\platform-tools\adb.exe"
if (-not $env:ANDROID_SERIAL) { $env:ANDROID_SERIAL = Get-PhoneDevice $adb }
if (-not $env:ANDROID_SERIAL) { throw "No phone: connect one over adb, or name it (ANDROID_SERIAL, BARDROID_DEVICE, phone-device.txt)" }
$app = Split-Path $PSScriptRoot; $work = Join-Path $app "build\mouse-feel"; $pkg = "com.underarmcape.mousefeel"
New-Item -ItemType Directory -Force (Join-Path $work "classes") | Out-Null
$java = (Get-ChildItem (Join-Path $TC "jdk") -Recurse -Filter java.exe | Select-Object -First 1).FullName; $jbin = Split-Path $java
$bt = (Get-ChildItem (Join-Path $TC "android-sdk\build-tools") -Directory | Sort-Object Name | Select-Object -Last 1).FullName
$android = Join-Path $TC "android-sdk\platforms\android-34\android.jar"
function Run([string]$exe, [string[]]$with) {   # (a native tool's warnings on stderr are no errors)
  $eap = $ErrorActionPreference; $ErrorActionPreference = "Continue"
  try { $out = & $exe @with 2>&1 | ForEach-Object { "$_" } } finally { $ErrorActionPreference = $eap }
  if ($LASTEXITCODE -ne 0) { throw "$(Split-Path -Leaf $exe) failed: $($out -join ' / ')" }
}
$src = Join-Path $PSScriptRoot "mouse-feel"; $apk = Join-Path $work "mouse-feel.apk"; $raw = Join-Path $work "raw.apk"
Get-ChildItem (Join-Path $work "classes") -Recurse -Filter *.class | Remove-Item
Run "$jbin\javac.exe" @("-nowarn", "--release", "11", "-cp", $android, "-d", "$work\classes", "$src\MouseFeel.java", "$app\app\src\main\java\com\underarmcape\bardroid\MouseSpeed.java")
Run $java (@("-cp", "$bt\lib\d8.jar", "com.android.tools.r8.D8", "--min-api", "34", "--lib", $android, "--output", $work) +
  @(Get-ChildItem "$work\classes" -Recurse -Filter *.class | ForEach-Object { $_.FullName }))
Run "$bt\aapt2.exe" @("link", "-I", $android, "--manifest", "$src\AndroidManifest.xml", "-o", $raw)
Push-Location $work; try { Run "$jbin\jar.exe" @("uf", "raw.apk", "classes.dex") } finally { Pop-Location }
Run "$bt\zipalign.exe" @("-f", "4", $raw, $apk)
$key = Join-Path $work "test.keystore"
if (-not (Test-Path $key)) {
  Run "$jbin\keytool.exe" @("-genkeypair", "-keystore", $key, "-storepass", "android", "-alias", "test", "-keyalg", "RSA", "-keysize", "2048", "-validity", "9999", "-dname", "CN=test") }
Run $java @("-jar", "$bt\lib\apksigner.jar", "sign", "--ks", $key, "--ks-pass", "pass:android", $apk)

# the movements: name, steps of (dx, dy, wheel), ms between reports
$part = if ($Speed -ne 99 -and $Speed -gt 0) { 0.5 } else { 1 }   # (a fast pointer would stop at the display's edge)
function Same([int]$dx, [int]$dy, [int]$n) { , @(1..[int]($n * $part) | ForEach-Object { , @($dx, $dy, 0) }) }
$flick = @($(if ($part -lt 1) { 1, 3, 6, 10, 14, 14, 10, 6, 3, 1 } else { 1, 2, 4, 7, 11, 15, 18, 20, 20, 18, 15, 11, 7, 4, 2, 1 }) | ForEach-Object { , @($_, 0, 0) })
$moves = @(
  @("slow, 1 count", (Same 1 0 60), 8), @("3 counts", (Same 3 0 50), 8), @("8 counts", (Same 8 0 30), 8), @("14 counts", (Same 14 0 14), 8),
  @("fast, 24 counts", (Same 24 0 7), 8), @("up, 6 counts", (Same 0 -6 20), 8), @("slanted", (Same 7 -5 25), 8),
  @("a flick", $flick, 8), @("250 a second", (Same 5 0 50), 4),
  @("wheel, slowly", @(1..4 | ForEach-Object { , @(0, 0, 1) }), 180), @("wheel, fast", @(1..10 | ForEach-Object { , @(0, 0, 1) }), 28))

$moves = @($moves | Where-Object { $_[0] -like "*$Only*" })

$script:u = $null; $script:bad = 0
function Send([string]$line) { $script:u.StandardInput.Write($line + "`n"); $script:u.StandardInput.Flush() }
function Play($steps, [int]$ms) {
  $s = New-Object Text.StringBuilder
  # (the delays count from the device's time base: once that lies behind, all of it came at once)
  [void]$s.Append('{"id":1,"command":"updateTimeBase"}' + "`n")
  foreach ($e in $steps) {
    $ev = @(); if ($e[0]) { $ev += 2, 0, $e[0] }; if ($e[1]) { $ev += 2, 1, $e[1] }; if ($e[2]) { $ev += 2, 8, $e[2] }
    [void]$s.Append('{"id":1,"command":"inject","events":[' + (($ev + 0, 0, 0) -join ",") + "]}`n" + '{"id":1,"command":"delay","duration":' + $ms + "}`n")
  }
  $script:u.StandardInput.Write($s.ToString()); $script:u.StandardInput.Flush()
}
$script:reports = 0
function Rested([int]$sent) {   # what the small app says once the mouse rests and all reports sent are in (a line may come in the middle): x, y, wheel
  for ($i = 0; $i -lt 40; $i++) {
    $l = @(& $adb logcat -d -s "MouseFeel:I" | Select-String '(free|held) (-?[\d.]+) (-?[\d.]+) raw (-?\d+) (-?\d+) wheel (-?[\d.]+) reports (\d+), (.*)$')
    if ($l.Count -gt 0 -and [int]$l[-1].Matches[0].Groups[7].Value -ge $script:reports + $sent) {
      $g = $l[-1].Matches[0].Groups; $script:reports = [int]$g[7].Value
      return [pscustomobject]@{ How = $g[1].Value; X = [double]$g[2].Value; Y = [double]$g[3].Value; Wheel = [double]$g[6].Value; Curve = $g[8].Value.Trim() } }
    Start-Sleep -Milliseconds 80
  }
  throw "the small app did not get all reports: is it in front, and the virtual mouse there?"
}
$was = "$(& $adb shell settings get system pointer_speed)".Trim()
try {
  Set-PhoneAwake $adb
  $eap = $ErrorActionPreference; $ErrorActionPreference = "Continue"
  try { $null = & $adb install -r $apk 2>&1; if ($LASTEXITCODE -ne 0) { throw "the small app was not installed" } } finally { $ErrorActionPreference = $eap }
  if ($Speed -ne 99) { & $adb shell settings put system pointer_speed $Speed }
  & $adb logcat -c
  $psi = New-Object Diagnostics.ProcessStartInfo
  $psi.FileName = $adb; $psi.Arguments = "shell uinput -"; $psi.UseShellExecute = $false; $psi.CreateNoWindow = $true; $psi.RedirectStandardInput = $true
  $script:u = [Diagnostics.Process]::Start($psi)
  Send ('{"id":1,"command":"register","name":"Test Mouse","vid":1133,"pid":49271,"bus":"usb","configuration":[' +
    '{"type":"UI_SET_EVBIT","data":[1,2]},{"type":"UI_SET_KEYBIT","data":[272,273,274]},{"type":"UI_SET_RELBIT","data":[0,1,8]}]}')
  $got = @{}
  foreach ($how in "free", "hold") {
    & $adb shell "am start -n $pkg/com.underarmcape.bardroid.MouseFeel --es do $how >/dev/null 2>&1"
    # (in front, and the mouse held: right after a game the small app took longer to come up, and missed its first moves)
    $ready = if ($how -eq 'hold') { 'captured' } else { 'in front' }
    for ($i = 0; $i -lt 60 -and -not (& $adb logcat -d -s "MouseFeel:I" | Select-String $ready); $i++) { Start-Sleep -Milliseconds 250 }
    Start-Sleep -Milliseconds 1500
    Play (@(1..12 | ForEach-Object { , @(1, 0, 0); , @(2, 0, 0) }) + @(1..12 | ForEach-Object { , @(-1, 0, 0); , @(-2, 0, 0) })) 16   # (slow: the speed is learned)
    Start-Sleep -Milliseconds 800; $b = Rested 48
    if ($how -eq 'hold') { "[mousefeel] the app takes $($b.Curve)" }
    foreach ($m in $moves) {
      # (the fast one is four to seven reports long: Android's own tries lie up to 15 % apart, so their averages are compared)
      foreach ($turn in @(1, -1) * ($Times * $(if ($m[0] -like "fast*") { 12 } else { 1 }))) {   # (Android puts a new mouse's pointer in the middle; there and back keeps it about there)
        $a = $b; Play @($m[1] | ForEach-Object { , @(($turn * $_[0]), ($turn * $_[1]), $_[2]) }) $m[2]; $b = Rested $m[1].Count
        if ($a.How -ne $(if ($how -eq "hold") { "held" } else { "free" })) { throw "the mouse is $($a.How), not $how" }
        $far = if ($m[1][0][2]) { $b.Wheel - $a.Wheel } else { [Math]::Sqrt([Math]::Pow($b.X - $a.X, 2) + [Math]::Pow($b.Y - $a.Y, 2)) }
        $got["$how $($m[0])"] += @($far)
      }
    }
  }
  foreach ($m in $moves) {
    $f = $got["free $($m[0])"]; $h = $got["hold $($m[0])"]
    $fa = ($f | Measure-Object -Average).Average; $ha = ($h | Measure-Object -Average).Average
    $off = if ($fa) { 100 * ($ha / $fa - 1) } else { 999 }
    $ok = [Math]::Abs($off) -le 3; if (-not $ok) { $script:bad++ }
    "[mousefeel] {0} {1,-16} Android {2,7:n1}  held {3,7:n1}  {4,5:n1} %   ({5} | {6})" -f $(if ($ok) { "PASS" } else { "FAIL" }), $m[0], $fa, $ha, $off,
      (($f | ForEach-Object { $_.ToString("n1") }) -join ", "), (($h | ForEach-Object { $_.ToString("n1") }) -join ", ")
  }
} finally {
  if ($script:u) { try { $script:u.StandardInput.Close(); if (-not $script:u.WaitForExit(3000)) { $script:u.Kill() } } catch {} }
  if ($Speed -ne 99) { if ($was -match '^-?\d+$') { & $adb shell settings put system pointer_speed $was } else { & $adb shell settings delete system pointer_speed | Out-Null } }
  $null = & $adb uninstall $pkg
}
"[mousefeel] $(if ($script:bad) { "$($script:bad) FAILED" } else { 'ALL PASS' })"
exit $script:bad
