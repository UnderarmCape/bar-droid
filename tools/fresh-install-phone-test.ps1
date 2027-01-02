# The first run end to end on the dev phone (RC 0.2.0 item 9, docs/DELIVERY.md): the app's data cleared (pm clear) as a
# new player's phone, then the launcher's "start skirmish" (a developer build: the install, BAR's update and the first
# game, as Play does) timed from the start to the installed status and to the game's first simulated frame, and the
# space the app takes measured after. The player's things on the dev phone are backed up to the laptop first and put
# back after, the run ending as it may: replays (demos), saves, maps, widget settings (LuaUI/Config), springsettings.cfg,
# the launcher's settings (shared_prefs) and the app's runtime permissions (the microphone's never touched: it stays as
# the phone has it). One line a step in build\phone-round\<stamp>-fresh.txt.
#   powershell -ExecutionPolicy Bypass -File tools\fresh-install-phone-test.ps1 [-Minutes 75] [-Device <serial>]
# -Player: as a player meets it, twice, each from cleared data: the app's icon tapped, nothing else. The download starts
# by itself and BAR's lobby opens at its end (Front); with another app in front at the end a notification says it is ready,
# nothing jumps over the other app, and the launcher opened again starts BAR (Away). Pictures in build\fresh-*.png.
# The dev phone only (never the Fold7: its player's data would go); held by devphone-lock.ps1 for the whole run (the
# download cannot be cut into chunks). The backup stays in ..\toolchain\tmp\fresh-backup\<stamp> until removed by hand.
param([int]$Minutes = 75, [string]$Device = "", [string]$Who = "fresh", [switch]$Player)
$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "toolchain.ps1")
$env:ANDROID_USER_HOME = Join-Path $TC "home\.android"
$adb = Join-Path $TC "android-sdk\platform-tools\adb.exe"
if (-not $Device) { $Device = Get-PhoneDevice $adb }
if (-not $Device) { throw "no dev phone (BARDROID_DEVICE, or ..\phone-device.txt)" }
$pkg = "com.underarmcape.bardroid"
$lockTool = "C:\Tools\BARANDROID\bar-droid-engine\tools\engine-sim\devphone-lock.ps1"
$stamp = Get-Date -Format "yyyyMMdd-HHmm"
$back = Join-Path $TC "tmp\fresh-backup\$stamp"
$tarFile = Join-Path $back "app-data.tar"
$resultDir = Join-Path (Split-Path -Parent $PSScriptRoot) "build\phone-round"
New-Item -ItemType Directory -Force $back, $resultDir | Out-Null
$result = Join-Path $resultDir "$stamp-fresh.txt"
$keep = @("files/bar/demos", "files/bar/Saves", "files/bar/maps", "files/bar/LuaUI/Config", "files/bar/springsettings.cfg",
  "shared_prefs")

function Say([string]$line) { Write-Host $line; Add-Content -Encoding utf8 $result $line }
function InApp([string]$command) { & $adb -s $Device exec-out run-as $pkg sh -c $command }
function Granted() {   # the app's runtime permissions granted now (dumpsys package: "<name>: granted=true")
  $lines = & $adb -s $Device shell dumpsys package $pkg
  $inRuntime = $false
  foreach ($l in $lines) {
    if ($l -match 'runtime permissions:') { $inRuntime = $true; continue }
    if ($inRuntime -and $l -match '^\s+([\w.]+): granted=true') { $Matches[1] }
    elseif ($inRuntime -and $l -notmatch '^\s+[\w.]+: granted=') { $inRuntime = $false }
  }
}
function MicLine() {   # the microphone's permission line, its flags with it (USER_FIXED: denied for good)
  "$(& $adb -s $Device shell dumpsys package $pkg | Select-String -Pattern 'android\.permission\.RECORD_AUDIO: granted=' | Select-Object -Last 1)".Trim()
}
function Kb([string]$path) { $v = "$(InApp "du -sk $path 2>/dev/null | tail -1")".Trim(); if ($v -match '^(\d+)') { [long]$Matches[1] } else { 0 } }

function InLog([string]$pattern) { "$(InApp "grep -a -E '$pattern' files/logs/launcher.old.log files/logs/launcher.log 2>/dev/null | tail -1")".Trim() }
function Front { "$(& $adb -s $Device shell "dumpsys activity activities 2>/dev/null | grep -e topResumedActivity | head -n 1")".Trim() }
function Wait-Until([scriptblock]$test, [int]$seconds) {
  $end = (Get-Date).AddSeconds($seconds)
  while ((Get-Date) -lt $end) { if (& $test) { return $true }; Start-Sleep 2 }
  return [bool](& $test)
}
function Picture([string]$name) {
  $file = Join-Path (Split-Path -Parent $PSScriptRoot) "build\fresh-$name.png"
  cmd /c "$adb -s $Device exec-out screencap -p > $file"
}
function Check([bool]$ok, [string]$what, [string]$more = "") { Say "$(if ($ok) { 'PASS' } else { 'FAIL' }) $what$(if (-not $ok -and $more) { ": $more" })" }
function LobbyUp { (Front) -match [regex]::Escape("$pkg/.GameActivity") -and [bool](InLog '\[bardroid-lobby\]') }   # (the lobby widget's own lines: it runs)
function Player-Run([bool]$away) {
  $tag = if ($away) { "away" } else { "front" }
  & $adb -s $Device shell pm clear $pkg | Out-Null
  # (the notification's own permission, for the run that looks for it; the other meets Android's question as a player does)
  if ($away) { & $adb -s $Device shell pm grant $pkg android.permission.POST_NOTIFICATIONS 2>$null }
  Set-PhoneAwake $adb $Device
  & $adb -s $Device shell input keyevent KEYCODE_HOME
  $t0 = Get-Date
  & $adb -s $Device shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$pkg/.StartActivity" | Out-Null
  Check (Wait-Until { InLog 'BAR is not installed: it downloads by itself' } 30) "${tag}: the download starts by itself from the icon" (Front)
  Picture "$tag-1-start"
  # (Android asks about notifications over the launcher: put aside with Back, or it still lies over BAR at the end)
  if (-not $away) {
    $asked = Wait-Until { (Front) -match 'GrantPermissionsActivity' } 5
    if ($asked) { & $adb -s $Device shell input keyevent KEYCODE_BACK }
    Check (Wait-Until { (Front) -match [regex]::Escape("$pkg/.LauncherActivity") } 10) "${tag}: Android's question answered, the launcher in front" (Front)
  }
  Start-Sleep 60
  Picture "$tag-2-bar"
  if ($away) { & $adb -s $Device shell input keyevent KEYCODE_HOME }
  $last = ""; $done = $false; $bad = ""; $mid = $false
  while (((Get-Date) - $t0).TotalMinutes -lt 30) {
    Start-Sleep 5
    $s = InLog '\[svc\]'
    if ($s -ne $last) { Write-Host ("  {0:mm\:ss} {1}" -f ((Get-Date) - $t0), $s); $last = $s }
    if (-not $mid -and -not $away -and ((Get-Date) - $t0).TotalMinutes -gt 2.5) { Picture "$tag-3-middle"; $mid = $true }
    $bad = InLog '\[svc\] (install failed|launch failed|install stopped|X server did not)'
    if ($bad) { break }
    if (InLog '\[svc\] installed') { $done = $true; break }
  }
  $min = [math]::Round(((Get-Date) - $t0).TotalMinutes, 1)
  Check $done "${tag}: installed after $min min" "$bad (last: $last)"
  if (-not $done) { Picture "$tag-4-failed"; return }
  if ($away) {
    Check (Wait-Until { InLog 'installed with the launcher out of sight' } 20) "${tag}: BAR waits for the player at the end"
    Start-Sleep 10
    $top = Front
    Check ($top -and $top -notmatch [regex]::Escape($pkg)) "${tag}: nothing jumps over the other app" $top
    $note = "$(& $adb -s $Device shell "dumpsys notification --noredact 2>/dev/null | grep -E 'NotificationRecord.*pkg=$pkg .*id=2 '")".Trim()
    Check ([bool]$note) "${tag}: a notification says BAR is ready"
    & $adb -s $Device shell am start -n "$pkg/.LauncherActivity" -f 0x10000000 | Out-Null   # (what its tap opens)
  }
  Check (Wait-Until { LobbyUp } 150) "${tag}: BAR's lobby opens by itself" (Front)
  Start-Sleep 20
  Picture "$tag-5-lobby"
  & $adb -s $Device shell am force-stop $pkg
}

$taken = & $lockTool take $Who -Minutes $Minutes
if ("$taken" -notmatch '^taken') { throw "the dev phone is busy: $taken" }
Say "fresh install on the dev phone, $stamp (the backup: $back)"
$restored = $false
try {
  & $adb -s $Device shell am force-stop $pkg
  $before = [math]::Round((Kb "files") / 1MB, 2)
  # 1. the backup: a tar of what exists (binary through cmd's redirection; PowerShell's would re-encode it)
  $have = @($keep | Where-Object { "$(InApp "[ -e $_ ] && echo yes")".Trim() -eq "yes" })
  cmd /c "$adb -s $Device exec-out run-as $pkg tar -cf - $($have -join ' ') > $tarFile"   # (no spaces in these paths)
  $listing = @(& tar.exe -tf $tarFile 2>$null)
  $entries = $listing.Count
  $mb = [math]::Round((Get-Item $tarFile).Length / 1MB, 1)
  # (every path kept must be in it, and the phone's file count matched: a tar cut short clears nothing)
  $missing = @($have | Where-Object { $p = $_; -not ($listing | Where-Object { $_ -eq $p -or $_ -like "$p/*" } | Select-Object -First 1) })
  $phoneCount = 0; [void][int]::TryParse("$(InApp "find $($have -join ' ') 2>/dev/null | wc -l")".Trim(), [ref]$phoneCount)
  if ($entries -lt 1 -or $missing -or [math]::Abs($phoneCount - $entries) -gt 2) {
    throw "the backup is incomplete (${tarFile}: $entries entries, the phone $phoneCount, missing $($missing -join ', ')): nothing cleared"
  }
  $perms = @(Granted)
  $micBefore = MicLine
  Set-Content -Encoding utf8 (Join-Path $back "permissions.txt") $perms
  Say "backup: $($have -join ', ') - $entries entries, $mb MB; permissions granted: $($perms -join ', '); the app's data before: $before GB"

  if ($Player) { foreach ($away in $false, $true) { Player-Run $away } } else {

  # 2. a new player's phone: the app's data gone, then the launcher's start (install, update, first game)
  & $adb -s $Device shell pm clear $pkg | Out-Null
  Set-PhoneAwake $adb $Device
  $t0 = Get-Date
  & $adb -s $Device shell am start -n "$pkg/.LauncherActivity" --es start skirmish | Out-Null
  $installedAt = $null; $frameAt = $null; $failed = $null; $lastStatus = ""
  $until = $t0.AddMinutes($Minutes - 10)
  while ((Get-Date) -lt $until) {
    Start-Sleep 5
    $log = "$(InApp "grep -a '\[svc\]' files/logs/launcher.log 2>/dev/null | tail -3")"
    $status = ($log -split "`n" | Where-Object { $_ } | Select-Object -Last 1)
    if ($status -and $status -ne $lastStatus) { Write-Host ("  {0:mm\:ss} {1}" -f ((Get-Date) - $t0), $status.Trim()); $lastStatus = $status }
    if (-not $installedAt -and "$(InApp "grep -a -c '\[svc\] installed' files/logs/launcher.log 2>/dev/null")".Trim() -ne "0") {
      $installedAt = Get-Date
    }
    # (an engine that ended before its first frame too: the first run waited out its minutes after one, 2026-11-22)
    $fail = "$(InApp "grep -a -E '\[svc\] (install failed|launch failed|no map|X server did not|virgl server did not|game ended with an error)' files/logs/launcher.log 2>/dev/null | tail -1")".Trim()
    if ($fail) { $failed = $fail; break }
    if ("$(InApp "grep -a -m1 -E '\[f=0*[1-9][0-9]*\]' files/bar/infolog.txt 2>/dev/null")".Trim()) { $frameAt = Get-Date; break }
  }
  $installMin = if ($installedAt) { [math]::Round(($installedAt - $t0).TotalMinutes, 1) } else { $null }
  $gameMin = if ($frameAt) { [math]::Round(($frameAt - $t0).TotalMinutes, 1) } else { $null }
  if ($frameAt) { Start-Sleep 20 }   # (the first game's own downloads and caches settled before the sizes)
  $files = [math]::Round((Kb "files") / 1MB, 2)
  $rootfs = [math]::Round((Kb "files/rootfs") / 1MB, 2)
  $bar = [math]::Round((Kb "files/bar") / 1MB, 2)
  $ext = "$(& $adb -s $Device shell "du -sk /sdcard/Android/data/$pkg 2>/dev/null | tail -1")".Trim()
  $extGb = if ($ext -match '^(\d+)') { [math]::Round([long]$Matches[1] / 1MB, 2) } else { "?" }
  $apkKb = "$(& $adb -s $Device shell "du -sk `$(dirname `$(pm path $pkg | head -1 | cut -d: -f2)) 2>/dev/null | tail -1")".Trim()
  $apkMb = if ($apkKb -match '^(\d+)') { [math]::Round([long]$Matches[1] / 1KB, 0) } else { "?" }
  # which engine played the first game: the phone engine the APK carries, unless launch-bar.sh set it aside (a new
  # container once lacked a library it links: the first game ended in 127, the official engine ran from then on)
  $phoneLine = "$(InApp "grep -a -E '\[launch\] (phone engine:|!!! phone engine)' files/logs/launcher.log 2>/dev/null | tail -1")".Trim()
  $setAside = "$(InApp "cat files/bar/.bardroid-phone-failed 2>/dev/null")".Trim()
  $hasPhone = "$(InApp "ls -d files/bar/engine/*-phone 2>/dev/null")".Trim()
  if ($failed) { Say "FAIL the first run: $failed" }
  elseif (-not $frameAt) { Say "FAIL the first run: no game frame within $($Minutes - 10) min (last: $lastStatus)" }
  else { Say "PASS the first run: installed after $installMin min, the first game's first frame after $gameMin min" }
  if ($hasPhone -and ($setAside -or $phoneLine -match '!!!')) { Say "FAIL the phone engine set aside: $phoneLine" }
  elseif ($hasPhone) { Say "PASS the first game on the phone engine: $phoneLine" }
  Say "space after: the app's data $files GB (container $rootfs GB, BAR $bar GB), shared storage $extGb GB, the APK $apkMb MB"
  }
} finally {
  # 3. the player's things back, whatever happened above
  try {
    & $adb -s $Device shell am force-stop $pkg
    if (Test-Path $tarFile) {
      & $adb -s $Device push $tarFile /data/local/tmp/bardroid-fresh.tar | Out-Null
      InApp "rm -rf files/bar/demos files/bar/Saves files/bar/maps files/bar/LuaUI/Config; mkdir -p files/bar/LuaUI; tar -xf /data/local/tmp/bardroid-fresh.tar && echo restored" |
        ForEach-Object { if ($_ -eq "restored") { $script:restored = $true } }
      & $adb -s $Device shell rm -f /data/local/tmp/bardroid-fresh.tar
    }
    $now = @(Granted)
    foreach ($p in (Get-Content (Join-Path $back "permissions.txt") -ErrorAction SilentlyContinue)) {
      if ($p -and $p -ne "android.permission.RECORD_AUDIO" -and $now -notcontains $p) { & $adb -s $Device shell pm grant $pkg $p 2>$null }
    }
    Say $(if ($restored) { "put back: the backup unpacked, the permissions as before (the microphone's untouched)" } else { "FAIL put back: the backup did not unpack ($tarFile)" })
    # (pm clear resets the microphone's too: 2026-11-23 its "denied for good" was gone after the first run, and speak to
    # chat brought up Android's "Allow ... to record audio?" in lobbychat-phone-test; the test never touches it)
    $micAfter = MicLine
    if ($micBefore -and $micAfter -ne $micBefore) { Say "NOTE the microphone's permission, never touched here: before '$micBefore', now '$micAfter' (pm clear reset it)" }
  } finally {
    & $adb -s $Device shell am force-stop $pkg
    & (Join-Path $PSScriptRoot "devphone.ps1") dark | Out-Null
    & $lockTool free $Who | Out-Null
  }
}
Say "results: $result"
if (-not $restored -or (Get-Content $result | Select-String -CaseSensitive '\bFAIL\b')) { exit 1 }
