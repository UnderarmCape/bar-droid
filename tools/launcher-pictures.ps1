# The launcher drawn on the laptop, every page on every screen shape, and its first start, controls and settings checked:
# Robolectric runs Android's own view code on the JVM (app/src/test/.../LauncherPicturesTest.java). No phone, no emulator,
# and BAR never starts. Pictures: build\launcher-pictures.
#   powershell -ExecutionPolicy Bypass -File tools\launcher-pictures.ps1
$ErrorActionPreference = "Stop"
$App = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot "toolchain.ps1")
$Out = Join-Path $App "build\launcher-pictures"
Remove-Item -Recurse -Force $Out -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $Out | Out-Null
$ErrorActionPreference = "Continue"
cmd /c "call `"$App\scripts\env.bat`" && call `"$App\gradlew.bat`" -p `"$App`" --no-daemon -q :app:testDebugUnitTest -PbardroidAbi=arm64-v8a"
$rc = $LASTEXITCODE
foreach ($f in Get-ChildItem (Join-Path $App "app\build\test-results\testDebugUnitTest") -Filter *.xml -ErrorAction SilentlyContinue) {
    $x = ([xml](Get-Content -Raw $f.FullName)).testsuite
    foreach ($t in $x.testcase) {
        $bad = @(@($t.failure) + @($t.error) | Where-Object { $_ })
        if ($bad) { "FAIL $($t.name): " + (($bad | ForEach-Object { $_.message }) -join "; ") } else { "PASS $($t.name) ($($t.time) s)" }
    }
}
"$(@(Get-ChildItem $Out -Filter *.png).Count) pictures in $Out"
if ($rc -eq 0) { "ALL PASS" } else { "FAILED (exit $rc)" }
exit $rc
