# InputMode.java (which controls have the game: touch, the gamepad, or the mouse and keyboard) on the toolchain's JDK:
# keys and mouse movements never bring the touch controls up, a palm, a shaken table or a worn stick changes nothing.
#   powershell -ExecutionPolicy Bypass -File tools\input-mode-test.ps1
$ErrorActionPreference = "Stop"
$App = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot "toolchain.ps1")
$Work = Join-Path $App "build\input-mode-test"
$classes = Join-Path $Work "classes"
Remove-Item -Recurse -Force $classes -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $classes | Out-Null
$javac = (Get-ChildItem (Join-Path $TC "jdk") -Recurse -Filter javac.exe | Select-Object -First 1).FullName
$java = Join-Path (Split-Path $javac) "java.exe"
$env:JAVA_TOOL_OPTIONS = "-Duser.home=$(Join-Path $TC 'home') -Djava.io.tmpdir=$Work"
& $javac -nowarn -d $classes (Join-Path $PSScriptRoot "input-mode-test\InputModeTest.java") `
  (Join-Path $App "app\src\main\java\com\underarmcape\bardroid\InputMode.java")
if ($LASTEXITCODE -ne 0) { throw "javac failed" }
& $java -cp $classes com.underarmcape.bardroid.InputModeTest
exit $LASTEXITCODE
