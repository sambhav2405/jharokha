# Builds the signed release APK.  Usage:  .\build-release.ps1
$ErrorActionPreference = "Continue"
$root = $PSScriptRoot
$env:JAVA_HOME = "C:\Program Files\Java\jdk-21.0.12"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
Set-Location $root
"sdk.dir=" + ($env:ANDROID_HOME -replace '\','/') | Set-Content local.properties -Encoding ascii
$gradle = "C:\FaceSorterBuild\gradle\gradle-8.10.2\bin\gradle.bat"
for ($i = 1; $i -le 4; $i++) {
    & $gradle --no-daemon --console=plain :app:assembleRelease 2>&1 | ForEach-Object { $_.ToString() } | Set-Content "$root\build.log"
    $log = Get-Content "$root\build.log" -Raw
    if ($log -match "BUILD SUCCESSFUL" -or $log -notmatch "No such host|Could not GET|timed out|Premature|Connection reset") { break }
    Start-Sleep 20
}
Get-Content "$root\build.log" | Select-String "BUILD|^e: |error:|FAILED|What went wrong|Unresolved" | Select-Object -First 40
