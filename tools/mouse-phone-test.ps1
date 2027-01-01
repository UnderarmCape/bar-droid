# The mouse and keyboard on the dev phone with neither connected (Kailil, 2027-01-01: "play full BAR with mouse and
# keyboard ... uninterrupted"; InputMode, bardroid_mode.lua, launch-bar.sh's mode_before): Android's uinput tool makes a
# virtual mouse and keyboard, real input devices whose events take the path a connected one's do.
#   1. a skirmish started by touch: the app's interface;
#   2. the mouse moved: BAR's own interface, once, the game sideways; then -Seconds of keys, modifiers, moves, clicks and
#      the wheel, a palm's single touches between them: no change of interface in all that time;
#   3. three quick taps: the app's interface back; the mouse again: BAR's;
#      Before that the held mouse (MouseHold): the game takes it, keeps it after Escape, a click with the pointer pushed
#      against the top edge stays the game's (Android's shade opened there on 2027-01-01), and it is let go under
#      Android's shade and taken again after it; three taps let it go;
#   4. "Mouse and keyboard only" as BAR's Settings write it: on, five taps change nothing; off;
#   5. a skirmish started with the mouse connected: BAR's own interface from its first frame, and no Lua error.
# Pictures: build\mouse-<n>-*.png, to look at. What it changes (the launcher's settings, BAR's widget list, the engine's
# settings, each side's widgets) is kept on the phone first and put back at the end. Nothing on the laptop. ~8 minutes.
#   powershell -ExecutionPolicy Bypass -File tools\mouse-phone-test.ps1 [-Seconds 120]
param([int]$Seconds = 120)
$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "toolchain.ps1")
$env:USERPROFILE = Join-Path $TC "home"; $env:ANDROID_USER_HOME = Join-Path $env:USERPROFILE ".android"
$adb = Join-Path $TC "android-sdk\platform-tools\adb.exe"
if (-not $env:ANDROID_SERIAL) { $env:ANDROID_SERIAL = Get-PhoneDevice $adb }   # toolchain.ps1's choice: the dev phone
if (-not $env:ANDROID_SERIAL) { throw "No phone: connect one over adb, or name it (ANDROID_SERIAL, BARDROID_DEVICE, phone-device.txt)" }
$pkg = "com.underarmcape.bardroid"
$build = Join-Path (Split-Path $PSScriptRoot) "build"
$keep = "files/mouse-test-keep"
$kept = @("shared_prefs/bardroid.xml", "files/bar/LuaUI/Config/BYAR.lua", "files/bar/springsettings.cfg",
  "files/bar/LuaUI/Config/bardroid_widgets_touch.txt", "files/bar/LuaUI/Config/bardroid_widgets_mouse.txt",
  "files/bar/LuaUI/Config/bardroid_controls.txt")
$eye = "files/bar/LuaUI/Widgets/mousecam_test.lua"   # (says where the camera is; off the phone again at the end)
$script:bad = 0
$script:ended = $false   # (true at the last step: a run that stops before it is no pass)

function InApp([string]$command) { & $adb exec-out run-as $pkg sh -c $command }
function AppScript([string]$text) {
  $f = Join-Path $TC "tmp\mousetest.sh"
  New-Item -ItemType Directory -Force (Split-Path $f) | Out-Null
  [IO.File]::WriteAllText($f, $text.Replace("`r", ""), (New-Object Text.ASCIIEncoding))
  Invoke-AppScript $adb $f
}
function Say([bool]$ok, [string]$what, [string]$why = "") {
  if (-not $ok) { $script:bad++ }
  "[mousetest] $(if ($ok) { 'PASS' } else { 'FAIL' }) $what$(if (-not $ok -and $why) { ": $why" })"
}
# this run's lines of the app's log (after $from) and of the engine's
function AppLog([string]$pattern) { @(InApp "tail -n +$($script:from + 1) files/logs/launcher.log 2>/dev/null" | Select-String -Pattern $pattern | ForEach-Object { $_.Line }) }
function GameLog([string]$pattern) { @(InApp "grep -a -E '$pattern' files/bar/infolog.txt 2>/dev/null") }
function Changes { @(GameLog '\[bardroid-mode\] (mouse and keyboard, BAR|touch and gamepad, the app)') }
function Wait-For([scriptblock]$what, [int]$seconds) {
  $until = (Get-Date).AddSeconds($seconds)
  while ((Get-Date) -lt $until) { if (& $what) { return $true }; Start-Sleep -Milliseconds 700 }
  return $false
}
function Shot([string]$name) {
  & $adb shell screencap -p /sdcard/bardroid-mouseshot.png
  $eap = $ErrorActionPreference; $ErrorActionPreference = "Continue"   # (adb pull's progress line on stderr)
  try { $null = & $adb pull /sdcard/bardroid-mouseshot.png (Join-Path $build "mouse-$name.png") 2>&1 } finally { $ErrorActionPreference = $eap }
  & $adb shell rm -f /sdcard/bardroid-mouseshot.png
  "[mousetest] (a picture: build\mouse-$name.png)"
}
function Start-Skirmish {
  $script:from = [int]"$(InApp 'wc -l < files/logs/launcher.log 2>/dev/null')".Trim()
  InApp "rm -f files/bar/infolog.txt"
  & $adb shell am start -n "$pkg/.LauncherActivity" --es start skirmish | Out-Null
  # (a frame past the first second: the widgets run, the changes over can be made)
  $up = Wait-For { @(GameLog '^\[t=[^]]*\]\[f=0*[1-9][0-9]+\]').Count -gt 0 } 360
  # (the app begins a new log once the old one is large: this start's lines are all of it then)
  if ([int]"$(InApp 'wc -l < files/logs/launcher.log 2>/dev/null')".Trim() -lt $script:from) { $script:from = 0 }
  $up
}

# the virtual devices: uinput reads its lines from here as they are written (EV_KEY 1, EV_REL 2; REL_X 0, REL_Y 1,
# REL_WHEEL 8; BTN_LEFT 272, BTN_RIGHT 273)
function Ev([int]$id, [int[]]$events) {
  $script:u.StandardInput.Write('{"id":' + $id + ',"command":"inject","events":[' + (($events + @(0, 0, 0)) -join ",") + "]}`n")
  $script:u.StandardInput.Flush()
}
# (not "Move": PowerShell's alias for Move-Item runs instead of a function of that name, and the first run ended there)
function Move-Mouse([int]$dx, [int]$dy, [int]$steps = 12) { for ($i = 0; $i -lt $steps; $i++) { Ev 1 @(2, 0, $dx, 2, 1, $dy); Start-Sleep -Milliseconds 16 } }
# what has the input now: the game's window, or something of Android's over it (the notification shade)
function Focus { "$(& $adb shell "dumpsys window 2>/dev/null | grep -m 1 mCurrentFocus")".Trim() -replace '^mCurrentFocus=', '' }
function Key([int]$code, [int]$ms = 60) { Ev 2 @(1, $code, 1); Start-Sleep -Milliseconds $ms; Ev 2 @(1, $code, 0) }
function Click([int]$button) { Ev 1 @(1, $button, 1); Start-Sleep -Milliseconds 50; Ev 1 @(1, $button, 0) }
# where the camera is now, and how far it went while something was done (the widget's line, twice a second)
function Camera { Start-Sleep -Milliseconds 1300; $l = @(GameLog '\[mousecam\]')[-1]; , @([regex]::Match("$l", '\[mousecam\] (-?\d+) (-?\d+) (-?\d+)').Groups[1..3] | ForEach-Object { [int]$_.Value }) }
function Went([scriptblock]$what) { $a = Camera; & $what; $b = Camera; [int][Math]::Sqrt([Math]::Pow($b[0] - $a[0], 2) + [Math]::Pow($b[1] - $a[1], 2) + [Math]::Pow($b[2] - $a[2], 2)) }
function Interface { [regex]::Match("$(@(GameLog '\[mouseui\]')[-1])", '\[mouseui\] (.*) ->').Groups[1].Value }
$pc = 'edges 1 1 double click 200 camera lock 1'
function Settings { [regex]::Match("$(@(GameLog '\[mouseset\]')[-1])", '\[mouseset\] (.*) ->').Groups[1].Value }
function Tap([int]$n) {
  Assert-GameInFront $adb
  $size = [regex]::Match(((& $adb shell wm size) -join " "), '(\d+)x(\d+)\s*$')
  $m = [Math]::Min([int]$size.Groups[1].Value, [int]$size.Groups[2].Value) / 2   # (on the map however the phone is turned)
  & $adb shell "for i in $((1..$n) -join ' '); do input tap $([int]$m) $([int]$m); sleep 0.3; done"
}

& $adb shell am force-stop $pkg
$stray = Get-StrayWidgets $adb @("mousecam_test.lua")
if ($stray) { "[mousetest] warning: widgets on the phone that are not the app's (they run in the test's game): $($stray -join ', ')" }
AppScript ("rm -rf $keep; mkdir -p $keep`n" + (($kept | ForEach-Object { "[ -f $_ ] && cp -p $_ $keep/`n" }) -join "") +
  "sed -i -E 's/name=.mouseOnly. value=.(true|false)./name=`"mouseOnly`" value=`"false`"/; s/(name=.firstInput.>)[a-z]+/\1touch/; /name=.mouseScale/d' shared_prefs/bardroid.xml`n" +
  "printf 'LogFlushLevel = 0\nMouseDragScrollThreshold = 0.3\n' > files/bar/dev-springsettings.cfg; true`n")
Send-AppFile $adb (Join-Path $PSScriptRoot "mouse-phone-test\mousecam_test.lua") $eye
$script:u = $null
try {
  Set-PhoneAwake $adb
  # 1. by touch
  if (-not (Start-Skirmish)) { Say $false "a skirmish started by touch" "no game frame in 6 minutes"; return }
  Say (@(AppLog 'controls at the start: touch').Count -gt 0) "the game started with the touch controls"
  Say (@(GameLog '\[bardroid-mode\] controls touch, the app').Count -gt 0) "its interface is the app's"
  if (@(GameLog 'no widget handler: this side for the whole game').Count -gt 0) {
    Say $false "the interface can change in a game" "BAR's official engine runs, not the phone engine"; return }
  Start-Sleep 4
  $sizes = Interface
  Shot "1-touch"

  # 2. the mouse and the keyboard connect
  $psi = New-Object Diagnostics.ProcessStartInfo
  $psi.FileName = $adb; $psi.Arguments = "shell uinput -"; $psi.UseShellExecute = $false; $psi.CreateNoWindow = $true
  $psi.RedirectStandardInput = $true
  $script:u = [Diagnostics.Process]::Start($psi)
  $script:u.StandardInput.Write('{"id":1,"command":"register","name":"Test Mouse","vid":1133,"pid":49271,"bus":"usb","configuration":[' +
    '{"type":"UI_SET_EVBIT","data":[1,2]},{"type":"UI_SET_KEYBIT","data":[272,273,274]},{"type":"UI_SET_RELBIT","data":[0,1,8]}]}' + "`n")
  $script:u.StandardInput.Write('{"id":2,"command":"register","name":"Test Keyboard","vid":1133,"pid":49948,"bus":"usb","configuration":[' +
    '{"type":"UI_SET_EVBIT","data":[1]},{"type":"UI_SET_KEYBIT","data":[' + ((1..88 + 96..111 + 125) -join ",") + "]}]}`n")
  $script:u.StandardInput.Flush()
  Start-Sleep 3
  Say (@(& $adb shell dumpsys input | Select-String "Test (Mouse|Keyboard)").Count -ge 2) "the virtual mouse and keyboard are there"
  Move-Mouse 12 6
  $ok = Wait-For { @(Changes).Count -ge 1 } 20
  $c = @(Changes)   # (one line alone is a string, its [0] a letter)
  Say ($ok -and $c[0] -match "mouse and keyboard, BAR's own interface") "the mouse moved: BAR's own interface" "$c"
  $c | ForEach-Object { "[mousetest] ($($_ -replace '^(\[[^\]]*\])+ ?', ''))" }
  Start-Sleep 3
  Shot "2-mouse"
  Move-Mouse 1 0 16; Move-Mouse -1 0 16   # (slowly: the app learns the pointer's speed, MouseSpeed.free)
  $ok = Wait-For { @(AppLog 'the mouse: held by the game').Count -ge 1 } 10
  Say $ok "the game holds the mouse"
  @(AppLog 'the mouse: held by the game') | Select-Object -Last 1 | ForEach-Object { "[mousetest] ($($_ -replace '^.*the mouse: ', ''))" }
  $learned = @(AppLog "the mouse's speed on a display of").Count
  Say ($learned -eq 1 -and @(AppLog 'held by the game.*\(a guess\)').Count -eq 0) "at the speed learned from Android's pointer" "learned $learned times"
  Say ((Settings) -eq $pc) "BAR's own edge scrolling, double click and camera lock" "$(Settings)"
  # the middle button as on a PC: held it drags the camera, a short click locks the mouse to the camera until the next
  # (BAR's Middle-click toggle, off in BAR's lobby settings: on for this run)
  $still = Went { Start-Sleep 1 }
  $drag = Went { Ev 1 @(1, 274, 1); Start-Sleep -Milliseconds 500; Move-Mouse 5 3 20 }
  $back = Went { Move-Mouse -5 -3 20; Ev 1 @(1, 274, 0) }
  Say ($still -lt 20 -and $drag -gt 100 -and $back -gt 100) "the middle button held drags the camera" "still $still, dragged $drag, back $back"
  $lock = Went { Click 274; Start-Sleep -Milliseconds 300; Move-Mouse 5 3 20 }
  $back = Went { Move-Mouse -5 -3 20 }
  $after = Went { Click 274; Start-Sleep -Milliseconds 300; Move-Mouse 5 3 20; Move-Mouse -5 -3 20 }
  Say ($lock -gt 100 -and $back -gt 100 -and $after -lt 20) "a middle click locks the mouse to the camera, the next one frees it" "locked $lock, back $back, freed $after"
  Key 1; Start-Sleep 1; Key 1; Start-Sleep 1
  Say (@(AppLog "the mouse: Android's pointer again").Count -eq 0) "Escape leaves it held"

  $keys = 16, 17, 18, 19, 30, 31, 32, 33, 34, 44, 45, 46, 47, 2, 3, 4   # Q W E R, A S D F G, Z X C V, 1 2 3
  $rnd = New-Object Random 7
  $until = (Get-Date).AddSeconds($Seconds); $n = 0; $palm = 0
  while ((Get-Date) -lt $until) {
    $n++
    Key $keys[$rnd.Next($keys.Count)]
    # (each move undone by the next: a walk of its own reached the top edge, whose status bar took a click, below)
    if ($n % 2) { $dx = $rnd.Next(-9, 10); $dy = $rnd.Next(-9, 10) } else { $dx = -$dx; $dy = -$dy }
    Move-Mouse $dx $dy 8
    if ($n % 3 -eq 0) { Click 272 }
    if ($n % 4 -eq 0) { Ev 2 @(1, 42, 1); Click 273; Ev 2 @(1, 42, 0) }       # Shift + the right button
    if ($n % 5 -eq 0) { Ev 1 @(2, 8, $(if ($n % 2) { 1 } else { -1 })) }
    if ($n % 7 -eq 0) { Ev 2 @(1, 29, 1); Key 46; Ev 2 @(1, 29, 0) }          # Ctrl + C
    if ($n % 40 -eq 0) { Tap 1; $palm++ }
  }
  $c = @(Changes)
  Say ($c.Count -eq 1) "$Seconds s of keys, moves, clicks and the wheel ($n rounds, $palm single touches): the interface never changed" "$($c.Count) changes: $($c -join ' / ')"
  Say (@(AppLog '\[input\] controls: (touch|gamepad)').Count -eq 0) "the app never took the controls back to touch or the gamepad"
  $f = Focus
  Say ($f -match 'bardroid') "nothing of Android's over the game after it" $f
  Shot "3-after-keys"
  # (BAR's own chat shows the log's lines over the game, but those with "->")
  $seen = @(InApp "sed -n '/mouse and keyboard, BAR/,`$p' files/bar/infolog.txt 2>/dev/null" | Select-String '\[bardroid-' | Where-Object { $_.Line -notmatch '->' })
  Say ($seen.Count -eq 0) "no line of the app's in BAR's messages" "$($seen | Select-Object -First 3)"

  # 2b. the top edge, where BAR scrolls and has its buttons: with a free pointer Android shows its status bar over the
  # game once it rests there half a second, and a click then opens the notification shade (2027-01-01, before MouseHold)
  Move-Mouse 0 -60 40
  Start-Sleep -Milliseconds 1200
  Click 272
  Start-Sleep 1
  $f = Focus
  Say ($f -match 'bardroid') "a click with the mouse pushed against the top edge is the game's" $f
  Shot "3b-top-edge"
  Move-Mouse 0 30 20
  # Android's shade over the game and away again: the mouse let go, then held
  $let = @(AppLog "the mouse: Android's pointer again").Count; $held = @(AppLog 'the mouse: held by the game').Count
  & $adb shell cmd statusbar expand-notifications
  $ok = Wait-For { @(AppLog "the mouse: Android's pointer again").Count -gt $let } 8
  & $adb shell cmd statusbar collapse
  Start-Sleep 1
  Move-Mouse 2 0 16; Move-Mouse -2 0 16
  Say ($ok -and (Wait-For { @(AppLog 'the mouse: held by the game').Count -gt $held } 10)) "let go under Android's shade, held again after it" "let go: $ok"
  $let = @(AppLog "the mouse: Android's pointer again").Count

  # 3. back to touch, and to the mouse
  Start-Sleep 2
  Tap 3
  $ok = Wait-For { @(Changes).Count -ge 2 } 20
  Say ($ok -and @(Changes)[-1] -match "touch and gamepad, the app's interface") "three quick taps: the app's interface" "$(@(Changes)[-1])"
  Say (Wait-For { @(AppLog "the mouse: Android's pointer again").Count -gt $let } 5) "three quick taps let the mouse go"
  # (the minimap waits open for 7 s first, as at a game's start: bardroid_minimap.lua)
  $ok = Wait-For { ((Interface) -replace ' minimap.*') -eq ($sizes -replace ' minimap.*') } 4
  Say $ok "the interface as large as before the mouse, at once" "now $(Interface), before $sizes"
  Say (Wait-For { (Interface) -eq $sizes } 12) "the minimap small again" "now $(Interface), before $sizes"
  Shot "4-touch-again"
  Move-Mouse 12 6
  $ok = Wait-For { @(Changes).Count -ge 3 } 20
  Say ($ok -and @(Changes)[-1] -match "mouse and keyboard, BAR's own interface") "the mouse again: BAR's own interface" "$(@(Changes)[-1])"

  # 4. the hard switch, as BAR's Settings write it
  InApp "echo 'only 1' > files/bar/LuaUI/Config/bardroid_controls.txt"
  Say (Wait-For { @(AppLog "mouse and keyboard only: on \(BAR's settings\)").Count -gt 0 } 10) "Mouse and keyboard only, on"
  $before = @(Changes).Count
  Tap 5
  Start-Sleep 4
  Say (@(Changes).Count -eq $before) "five taps change nothing with it on" "$(@(Changes)[-1])"
  Start-Sleep 1
  InApp "echo 'only 0' > files/bar/LuaUI/Config/bardroid_controls.txt"
  Say (Wait-For { @(AppLog "mouse and keyboard only: off \(BAR's settings\)").Count -gt 0 } 10) "Mouse and keyboard only, off again"
  $errors = @(GameLog 'Error in|\[bardroid-mode\] error|bardroid_[a-z]+\.lua.*[Ee]rror')
  Say ($errors.Count -eq 0) "no Lua error in the game" "$($errors | Select-Object -First 3)"
  & $adb shell am force-stop $pkg
  Start-Sleep 2

  # 5. a game started with the mouse connected
  if (-not (Start-Skirmish)) { Say $false "a skirmish started with the mouse" "no game frame in 6 minutes"; return }
  Say (@(AppLog 'controls at the start: mouse').Count -gt 0) "with a mouse connected the game starts with it"
  Say (@(GameLog "\[bardroid-mode\] controls mouse, BAR's own interface").Count -gt 0) "BAR's own interface from the start"
  Start-Sleep 6
  Say (@(Changes).Count -eq 0) "nothing to change over after it" "$@(Changes)"
  $errors = @(GameLog 'Error in|\[bardroid-mode\] error|bardroid_[a-z]+\.lua.*[Ee]rror')
  Say ($errors.Count -eq 0) "no Lua error in that game" "$($errors | Select-Object -First 3)"
  # (the mouse's first move: held at once, its speed known from the game before)
  Move-Mouse 12 6
  Say (Wait-For { @(AppLog 'the mouse: held by the game').Count -eq 1 } 6) "held from its first move, its speed remembered"
  Say ((Settings) -eq $pc) "BAR's own edge scrolling, double click and camera lock again" "$(Settings)"
  $edge = Went { Move-Mouse 60 0 30; Start-Sleep 1 }
  Say ($edge -gt 100) "the map scrolls at the screen's edge" "$edge"
  Say (@(AppLog "the mouse's speed on a display of").Count -eq 0 -and @(AppLog 'held by the game.*\(a guess\)').Count -eq 0) "nothing to learn again"
  Shot "5-started-with-mouse"
  $script:ended = $true
} finally {
  if ($script:u -and -not $script:u.HasExited) { try { $script:u.StandardInput.Close() } catch {}; if (-not $script:u.WaitForExit(3000)) { $script:u.Kill() } }
  & $adb shell cmd statusbar collapse
  & $adb shell am force-stop $pkg
  # (a file there was none of before goes again)
  AppScript ((($kept | ForEach-Object { $b = $_.Split("/")[-1]; "if [ -f $keep/$b ]; then cp -p $keep/$b $_; else rm -f $_; fi`n" }) -join "") +
    "rm -rf $keep $eye files/bar/dev-springsettings.cfg`n")
  if ($script:bad) { "[mousetest] $($script:bad) FAILED" }
  elseif (-not $script:ended) { "[mousetest] FAIL the test stopped before its end" }
  else { "[mousetest] ALL PASS" }
}
