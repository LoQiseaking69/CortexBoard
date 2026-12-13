<#
CortexBoard local build for Windows (PowerShell 5.1 or 7+). No GitHub Actions needed.

  1. Finds a JDK 17+ (or downloads a portable Temurin 17 into .tools\).
  2. Finds the Android SDK (or downloads Google's command-line tools).
  3. Installs Android 36, build-tools 36.0.0, NDK 29.0.13113456 and CMake 3.31.6.
  4. Fetches llama.cpp at the pinned tag into third_party\llama.cpp (needs git).
  5. Optionally downloads and checks a GGUF model to bake into the APK.
  6. Runs the unit tests, builds the release APK and copies it to dist\.

Usage (or double-click build.cmd):
  .\build.cmd [-AcceptLicenses] [-BundleModel] [-ModelUrl URL] [-ModelName NAME] [-Install] [-Clean] [-SkipTests]
    -AcceptLicenses  accept the Android SDK licenses without prompting
    -BundleModel     bake a GGUF into the APK (default: lite APK; the app downloads or imports one)
    -ModelUrl        GGUF to bake in (default: Qwen3-0.6B Q8_0 from Hugging Face)
    -ModelName       display name for the bundled model (default: Qwen3-0.6B-Q8_0)
    -Install         install the APK on a connected device with adb
    -Clean           run gradle clean first
    -SkipTests       skip the unit tests

Signing: set CB_KEYSTORE_PATH, CB_KEYSTORE_PASSWORD, CB_KEY_ALIAS and CB_KEY_PASSWORD to sign with
your release key. Without them the release APK is signed with the local debug key.
Environment overrides: ANDROID_HOME (SDK location), JAVA_HOME (JDK location).
#>
param(
    [switch]$AcceptLicenses,
    [switch]$BundleModel,
    [string]$ModelUrl = 'https://huggingface.co/Qwen/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q8_0.gguf',
    [string]$ModelName = 'Qwen3-0.6B-Q8_0',
    [switch]$Install,
    [switch]$Clean,
    [switch]$SkipTests
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # makes Invoke-WebRequest much faster on 5.1
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$Root = $PSScriptRoot
Set-Location $Root

$Platform = 'android-36'
$BuildTools = '36.0.0'
$NdkVersion = '29.0.13113456'
$CmakeVersion = '3.31.6'
$CmdlineToolsBuild = '13114758'
$JdkMajor = 17
$LlamaTag = 'b11549'
$m = Select-String -Path 'app\build.gradle.kts' -Pattern '^val llamaTag = "([^"]+)"' | Select-Object -First 1
if ($m) { $LlamaTag = $m.Matches[0].Groups[1].Value }
$Asset = Join-Path $Root 'app\src\main\assets\models\model.gguf'
if ($PSBoundParameters.ContainsKey('ModelUrl')) { $BundleModel = $true }

function Log($msg)  { Write-Host "==> $msg" -ForegroundColor Cyan }
function Fail($msg) { Write-Host "ERROR: $msg" -ForegroundColor Red; exit 1 }

function Download($url, $dest) {
    Log "Downloading $url"
    Invoke-WebRequest -Uri $url -OutFile $dest -UseBasicParsing
}

function Run($exe, [string[]]$argList) {
    & $exe @argList
    if ($LASTEXITCODE -ne 0) { Fail "$exe exited with code $LASTEXITCODE" }
}

$Arch = if ($env:PROCESSOR_ARCHITECTURE -eq 'ARM64') { 'aarch64' } else { 'x64' }

# ---- 1. JDK -----------------------------------------------------------------
function Get-JavaMajor($javaExe) {
    if (-not (Test-Path $javaExe)) { return 0 }
    $out = (& cmd /c "`"$javaExe`" -version 2>&1") -join "`n"
    if ($out -match 'version "(\d+)(\.(\d+))?') {
        $major = [int]$Matches[1]
        if ($major -eq 1 -and $Matches[3]) { $major = [int]$Matches[3] }
        return $major
    }
    return 0
}

function Find-Jdk {
    $candidates = @()
    if ($env:JAVA_HOME) { $candidates += $env:JAVA_HOME }
    $candidates += (Join-Path $Root '.tools\jdk')
    $java = Get-Command java -ErrorAction SilentlyContinue
    if ($java) { $candidates += (Split-Path (Split-Path $java.Source -Parent) -Parent) }
    # Android Studio ships a JDK (jbr) that works for builds.
    $candidates += @(
        "$env:ProgramFiles\Android\Android Studio\jbr",
        "$env:LOCALAPPDATA\Programs\Android Studio\jbr"
    )
    foreach ($base in @("$env:ProgramFiles\Eclipse Adoptium", "$env:ProgramFiles\Java", "$env:ProgramFiles\Microsoft")) {
        if (Test-Path $base) { $candidates += (Get-ChildItem $base -Directory | ForEach-Object FullName) }
    }
    foreach ($dir in $candidates) {
        if (-not $dir) { continue }
        if ((Get-JavaMajor (Join-Path $dir 'bin\java.exe')) -ge $JdkMajor) { return $dir }
    }
    return $null
}

$JdkHome = Find-Jdk
if ($JdkHome) {
    Log "Using JDK at $JdkHome"
} else {
    Log "No JDK $JdkMajor+ found. Downloading portable Temurin $JdkMajor into .tools\jdk"
    $tmp = Join-Path ([IO.Path]::GetTempPath()) ("cortex-jdk-" + [guid]::NewGuid())
    New-Item -ItemType Directory -Path $tmp | Out-Null
    $zip = Join-Path $tmp 'jdk.zip'
    Download "https://api.adoptium.net/v3/binary/latest/$JdkMajor/ga/windows/$Arch/jdk/hotspot/normal/eclipse" $zip
    Expand-Archive -Path $zip -DestinationPath (Join-Path $tmp 'x') -Force
    $extracted = Get-ChildItem (Join-Path $tmp 'x') -Directory | Select-Object -First 1
    New-Item -ItemType Directory -Path (Join-Path $Root '.tools') -Force | Out-Null
    $target = Join-Path $Root '.tools\jdk'
    if (Test-Path $target) { Remove-Item $target -Recurse -Force }
    Move-Item $extracted.FullName $target
    Remove-Item $tmp -Recurse -Force
    $JdkHome = $target
}
$env:JAVA_HOME = $JdkHome
$env:Path = "$JdkHome\bin;$env:Path"

# ---- 2. Android SDK ----------------------------------------------------------
$Sdk = $env:ANDROID_HOME
if (-not $Sdk) { $Sdk = $env:ANDROID_SDK_ROOT }
if (-not $Sdk -and (Test-Path 'local.properties')) {
    $line = Get-Content 'local.properties' | Where-Object { $_ -like 'sdk.dir=*' } | Select-Object -First 1
    if ($line) { $Sdk = ($line.Substring(8) -replace '\\:', ':' -replace '\\\\', '\') }
}
if (-not $Sdk) { $Sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
New-Item -ItemType Directory -Path $Sdk -Force | Out-Null
$Sdk = (Resolve-Path $Sdk).Path
$env:ANDROID_HOME = $Sdk
Log "Using Android SDK at $Sdk"

$SdkManager = Join-Path $Sdk 'cmdline-tools\latest\bin\sdkmanager.bat'
if (-not (Test-Path $SdkManager)) {
    Log "Android command-line tools not found. Downloading them from Google"
    $tmp = Join-Path ([IO.Path]::GetTempPath()) ("cortex-clt-" + [guid]::NewGuid())
    New-Item -ItemType Directory -Path $tmp | Out-Null
    $zip = Join-Path $tmp 'clt.zip'
    Download "https://dl.google.com/android/repository/commandlinetools-win-${CmdlineToolsBuild}_latest.zip" $zip
    Expand-Archive -Path $zip -DestinationPath (Join-Path $tmp 'x') -Force
    New-Item -ItemType Directory -Path (Join-Path $Sdk 'cmdline-tools') -Force | Out-Null
    $latest = Join-Path $Sdk 'cmdline-tools\latest'
    if (Test-Path $latest) { Remove-Item $latest -Recurse -Force }
    Move-Item (Join-Path $tmp 'x\cmdline-tools') $latest
    Remove-Item $tmp -Recurse -Force
}

# ---- 3. SDK packages ---------------------------------------------------------
if ($AcceptLicenses) {
    Log "Accepting Android SDK licenses (-AcceptLicenses)"
    $yes = (1..30 | ForEach-Object { 'y' }) -join "`n"
    $yes | & $SdkManager "--sdk_root=$Sdk" --licenses | Out-Null
} elseif (-not (Test-Path (Join-Path $Sdk 'licenses\android-sdk-license'))) {
    Log "Review and accept the Android SDK licenses (or re-run with -AcceptLicenses)"
    Run $SdkManager @("--sdk_root=$Sdk", '--licenses')
}

$missing = @()
if (-not (Test-Path (Join-Path $Sdk 'platform-tools')))           { $missing += 'platform-tools' }
if (-not (Test-Path (Join-Path $Sdk "platforms\$Platform")))      { $missing += "platforms;$Platform" }
if (-not (Test-Path (Join-Path $Sdk "build-tools\$BuildTools")))  { $missing += "build-tools;$BuildTools" }
if (-not (Test-Path (Join-Path $Sdk "ndk\$NdkVersion")))          { $missing += "ndk;$NdkVersion" }
if (-not (Test-Path (Join-Path $Sdk "cmake\$CmakeVersion")))      { $missing += "cmake;$CmakeVersion" }
if ($missing.Count -gt 0) {
    Log "Installing SDK packages: $($missing -join ', ') (the NDK is about 1 GB)"
    Run $SdkManager (@("--sdk_root=$Sdk") + $missing)
} else {
    Log "SDK packages already installed"
}

# ---- 4. llama.cpp --------------------------------------------------------------
$git = Get-Command git -ErrorAction SilentlyContinue
if (-not $git) { Fail "git is required to fetch llama.cpp. Install Git for Windows and re-run." }
$llama = Join-Path $Root 'third_party\llama.cpp'
$haveTag = ''
if (Test-Path (Join-Path $llama '.git')) {
    # cmd /c keeps git's stderr from becoming a terminating error under PowerShell 5.1.
    $haveTag = (cmd /c "git -C `"$llama`" describe --tags --exact-match 2>nul")
}
if ($haveTag -ne $LlamaTag) {
    Log "Fetching llama.cpp $LlamaTag"
    $partial = "$llama.partial"
    if (Test-Path $partial) { Remove-Item $partial -Recurse -Force }
    Run 'git' @('clone', '--depth', '1', '--branch', $LlamaTag, 'https://github.com/ggml-org/llama.cpp.git', $partial)
    if (Test-Path $llama) { Remove-Item $llama -Recurse -Force }
    Move-Item $partial $llama
} else {
    Log "llama.cpp $LlamaTag already present"
}

# ---- 5. Model ----------------------------------------------------------------
function Test-Gguf($path) {
    if (-not (Test-Path $path)) { return $false }
    $fs = [IO.File]::OpenRead($path)
    try { $b = New-Object byte[] 4; $n = $fs.Read($b, 0, 4) } finally { $fs.Dispose() }
    return ($n -eq 4 -and [Text.Encoding]::ASCII.GetString($b) -eq 'GGUF')
}

$parked = $null
if ($BundleModel) {
    New-Item -ItemType Directory -Path (Split-Path $Asset) -Force | Out-Null
    $stamp = "$Asset.url"
    if ((Test-Gguf $Asset) -and (Test-Path $stamp) -and ((Get-Content $stamp -Raw) -eq $ModelUrl)) {
        Log "Model already downloaded"
    } else {
        Log "Downloading $ModelName (this can take a while)"
        Download $ModelUrl "$Asset.part"
        if (-not (Test-Gguf "$Asset.part")) { Remove-Item "$Asset.part" -Force; Fail "The download is not a GGUF file. Check -ModelUrl." }
        Move-Item "$Asset.part" $Asset -Force
        Set-Content -Path $stamp -Value $ModelUrl -NoNewline -Encoding ASCII
    }
    $buildModelName = $ModelName
    $flavor = $ModelName
} else {
    # A lite APK must not pick up weights left over from an earlier bundled build.
    if (Test-Path $Asset) {
        New-Item -ItemType Directory -Path (Join-Path $Root '.tools') -Force | Out-Null
        $parked = Join-Path $Root '.tools\model.gguf.parked'
        Move-Item $Asset $parked -Force
        Log "Lite build: set aside the bundled model for this build"
    }
    $buildModelName = 'none'
    $flavor = 'lite'
}

# ---- 6. Build ----------------------------------------------------------------
Set-Content -Path 'local.properties' -Value ("sdk.dir=" + ($Sdk -replace '\\', '/')) -Encoding ASCII
$version = (Get-Content (Join-Path $Root 'VERSION') -Raw).Trim()
$versionCode = [int]([DateTimeOffset]::UtcNow.ToUnixTimeSeconds() / 10)

$tasks = @()
if ($Clean) { $tasks += 'clean' }
if (-not $SkipTests) { $tasks += 'testReleaseUnitTest' }
$tasks += 'assembleRelease'
Log "Running gradlew $($tasks -join ' ')"
try {
    Run (Join-Path $Root 'gradlew.bat') ($tasks + @('--console=plain', "-PmodelName=$buildModelName", "-PmodelUrl=$ModelUrl",
        "-PversionName=$version-local", "-PversionCode=$versionCode"))
} finally {
    if ($parked -and (Test-Path $parked)) { Move-Item $parked $Asset -Force }
}

# ---- 7. Output ---------------------------------------------------------------
$apk = Join-Path $Root 'app\build\outputs\apk\release\app-release.apk'
if (-not (Test-Path $apk)) { Fail "Build finished but $apk was not found." }
New-Item -ItemType Directory -Path 'dist' -Force | Out-Null
$out = Join-Path $Root "dist\CortexBoard-$version-local-$flavor.apk"
Copy-Item $apk $out -Force
$hash = (Get-FileHash $out -Algorithm SHA256).Hash.ToLower()
Set-Content -Path "$out.sha256" -Value "$hash  $(Split-Path $out -Leaf)" -Encoding ASCII
$sizeMb = [math]::Round((Get-Item $out).Length / 1MB, 1)
Log "APK ready: $out ($sizeMb MB)"
if (-not $env:CB_KEYSTORE_PATH) { Write-Host "WARN: Signed with the local debug key. Set CB_KEYSTORE_* to sign with your release key." -ForegroundColor Yellow }

if ($Install) {
    $adb = Join-Path $Sdk 'platform-tools\adb.exe'
    cmd /c "`"$adb`" get-state >nul 2>&1"
    if ($LASTEXITCODE -ne 0) { Fail "No device found by adb. Connect a phone with USB debugging on." }
    Log "Installing on device"
    Run $adb @('install', '-r', $out)
}
