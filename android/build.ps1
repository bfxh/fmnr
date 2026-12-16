# 构建「终 · 中转站」安卓 APK（只用 JDK + Android SDK build-tools，不需要 Gradle）
# 用法： pwsh .\build.ps1
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "$env:LOCALAPPDATA\Android\Sdk" }
if (-not (Test-Path $sdk)) { $sdk = 'C:\Users\lbx13\android-sdk' }
$jdks = @($env:JAVA_HOME, 'C:\Program Files\Amazon Corretto\jdk21.0.13_0') | Where-Object { $_ -and (Test-Path "$_\bin\javac.exe") }
if (-not $jdks) { throw '找不到 JDK（需要 javac 11+）' }
$jd = Join-Path $jdks[0] 'bin'
$bt = Get-ChildItem "$sdk\build-tools" -Directory | Sort-Object Name | Select-Object -Last 1
$plat = Get-ChildItem "$sdk\platforms" -Directory | Sort-Object Name | Select-Object -Last 1
$androidJar = Join-Path $plat.FullName 'android.jar'
$bc = Join-Path $root 'libs\bcprov-jdk18on-1.80.jar'
if (-not (Test-Path $bc)) {
    New-Item -ItemType Directory -Force (Split-Path $bc) | Out-Null
    Invoke-WebRequest -Uri 'https://repo1.maven.org/maven2/org/bouncycastle/bcprov-jdk18on/1.80/bcprov-jdk18on-1.80.jar' -OutFile $bc
}
$env:PATH = "$jd;$($bt.FullName);$env:PATH"
$build = Join-Path $root 'build'
if (Test-Path $build) { Remove-Item -Recurse -Force $build }
New-Item -ItemType Directory -Force "$build\gen", "$build\classes", "$build\dex" | Out-Null

& "$($bt.FullName)\aapt2.exe" compile --dir "$root\res" -o "$build\res.zip"
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile 失败' }
& "$($bt.FullName)\aapt2.exe" link -o "$build\base.apk" -I $androidJar --manifest "$root\AndroidManifest.xml" `
    -R "$build\res.zip" --java "$build\gen" --min-sdk-version 26 --target-sdk-version 34 `
    --version-code 2 --version-name 0.2.0 --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link 失败' }

$srcs = @()
$srcs += Get-ChildItem -Recurse "$root\java" -Filter *.java | ForEach-Object { $_.FullName }
$srcs += Get-ChildItem -Recurse "$build\gen" -Filter *.java | ForEach-Object { $_.FullName }
& "$jd\javac.exe" -encoding UTF-8 -source 11 -target 11 -classpath "$androidJar;$bc" -d "$build\classes" @srcs
if ($LASTEXITCODE -ne 0) { throw 'javac 失败' }

$classes = Get-ChildItem -Recurse "$build\classes" -Filter *.class | ForEach-Object { $_.FullName }
& "$($bt.FullName)\d8.bat" --release --min-api 26 --lib $androidJar --output "$build\dex" @classes $bc
if ($LASTEXITCODE -ne 0) { throw 'd8 失败' }

Copy-Item "$build\base.apk" "$build\app-unsigned.apk" -Force
Push-Location "$build\dex"
& "$($bt.FullName)\aapt.exe" add "$build\app-unsigned.apk" classes.dex | Out-Null
Pop-Location
& "$($bt.FullName)\zipalign.exe" -f -p 4 "$build\app-unsigned.apk" "$build\app-aligned.apk"
$ks = Join-Path $env:USERPROFILE '.android\debug.keystore'
if (-not (Test-Path $ks)) { throw '找不到 debug.keystore（可用 Android Studio 或 keytool 生成）' }
& "$($bt.FullName)\apksigner.bat" sign --ks $ks --ks-pass pass:android --key-pass pass:android `
    --ks-key-alias androiddebugkey --out "$root\zhong-hub.apk" "$build\app-aligned.apk"
if ($LASTEXITCODE -ne 0) { throw 'apksigner 失败' }
& "$($bt.FullName)\apksigner.bat" verify "$root\zhong-hub.apk"
Write-Host "OK: $root\zhong-hub.apk ($((Get-Item "$root\zhong-hub.apk").Length) bytes)"