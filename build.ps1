<#
CortexBoard local build for Windows (PowerShell 5.1 or 7+). No GitHub Actions needed.
Untested on a real Windows machine by its author's tooling: please report the first lines of any error.

  0. Checks PowerShell, free disk space, the folder path and Windows long-path support.
  1. Finds a JDK 17+ (or downloads a portable Temurin 17 into .tools\).
  2. Finds the Android SDK (or downloads Google's command-line tools).
  3. Installs Android 36, build-tools 36.0.0, NDK 29.0.13113456 and CMake 3.31.6.
  4. Fetches llama.cpp at the pinned tag into third_party\llama.cpp (git, or a zip if git is missing).
  5. Optionally downloads and checks a GGUF model to bake into the APK.
  6. Runs the unit tests, builds the release APK (log in build-logs\) and copies it to dist\.

Usage (or double-click build.cmd):
  .\build.cmd [-AcceptLicenses] [-CheckOnly] [-BundleModel] [-ModelUrl URL] [-ModelName NAME] [-Install] [-Clean] [-SkipTests]
    -AcceptLicenses  accept the Android SDK licenses (needed once per computer)
    -CheckOnly       only report what is installed and what a build would download
    -BundleModel     bake a GGUF into the APK (default: lite APK; the app downloads or imports one)
    -ModelUrl        GGUF to bake in (default: Qwen3-0.6B Q8_0 from Hugging Face)
    -ModelName       display name for the bundled model (default: Qwen3-0.6B-Q8_0)
    -Install         install the APK on a connected phone with adb
    -Clean           run gradle clean first
    -SkipTests       skip the unit tests

Signing: set CB_KEYSTORE_PATH, CB_KEYSTORE_PASSWORD, CB_KEY_ALIAS and CB_KEY_PASSWORD to sign with
your release key. Without them the release APK is signed with the local debug key.
Environment overrides: ANDROID_HOME (SDK location), JAVA_HOME (JDK location).
#>
param(
    [switch]$AcceptLicenses,
    [switch]$CheckOnly,
    [switch]$BundleModel,
    [string]$ModelUrl = 'https://huggingface.co/Qwen/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q8_0.gguf',
    [string]$ModelName = 'Qwen3-0.6B-Q8_0',
    [switch]$Install,
    [switch]$Clean,
    [switch]$SkipTests
)

$ProjectSlug = 'cortexboard'
$NeedGb = 15
$JdkMajor = 17
$JdkExact = $true   # app/build.gradle.kts sets jvmToolchain(17)
$CmdlineToolsBuild = '13114758'
$NdkVersion = '29.0.13113456'
$CmakeVersion = '3.31.6'
$SdkPackages = @('platform-tools', 'platforms;android-36', 'build-tools;36.0.0', "ndk;$NdkVersion", "cmake;$CmakeVersion")

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # makes Invoke-WebRequest much faster on 5.1
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$Root = $PSScriptRoot
Set-Location $Root

function Log($msg)  { Write-Host "==> $msg" -ForegroundColor Cyan }
function Warn($msg) { Write-Host "WARN: $msg" -ForegroundColor Yellow }
function Ok($msg)   { Write-Host "  ok  $msg" -ForegroundColor Green }
function Fail($msg) { Write-Host ""; Write-Host "ERROR: $msg" -ForegroundColor Red; exit 1 }

# Downloads with three tries, so a dropped connection doesn't end the build.
function Download($url, $dest) {
    for ($try = 1; $try -le 3; $try++) {
        try {
            Log "Downloading $url"
            Invoke-WebRequest -Uri $url -OutFile $dest -UseBasicParsing
            return
        } catch {
            if ($try -eq 3) { Fail "Could not download $url`n       $($_.Exception.Message)`n       Check your internet connection, proxy or firewall, then run the script again." }
            Warn "Download failed ($($_.Exception.Message)). Retrying in 5 seconds."
            Start-Sleep -Seconds 5
        }
    }
}

function Run($exe, [string[]]$argList) {
    & $exe @argList
    if ($LASTEXITCODE -ne 0) { Fail "$exe exited with code $LASTEXITCODE" }
}

$Arch = if ($env:PROCESSOR_ARCHITECTURE -eq 'ARM64') { 'aarch64' } else { 'x64' }

# local.properties is read as ISO-8859-1: characters outside ASCII are written as \uXXXX.
function ConvertTo-PropertiesValue([string]$value) {
    $sb = New-Object System.Text.StringBuilder
    foreach ($ch in ($value -replace '\\', '/').ToCharArray()) {
        if ([int]$ch -gt 126) { [void]$sb.AppendFormat('\u{0:x4}', [int]$ch) }
        elseif ($ch -eq ':') { [void]$sb.Append('\:') }
        else { [void]$sb.Append($ch) }
    }
    return $sb.ToString()
}
function ConvertFrom-PropertiesValue([string]$value) {
    $v = [regex]::Replace($value, '\\u([0-9a-fA-F]{4})', { param($m) [string][char][Convert]::ToInt32($m.Groups[1].Value, 16) })
    return ($v -replace '\\:', ':' -replace '\\\\', '\')
}

# ---- 0. Preflight --------------------------------------------------------------
Log "Checking this computer"
if ($PSVersionTable.PSVersion.Major -lt 5) { Fail "PowerShell 5.1 or newer is required (this is $($PSVersionTable.PSVersion))." }
Ok "PowerShell $($PSVersionTable.PSVersion)"
if ($Root -match '[^\x20-\x7E]') {
    Warn "The folder path has non-English characters: $Root`n      Gradle and Android tools can fail on such paths. If the build fails, move the folder to something like C:\src\$ProjectSlug."
}
if ($Root -like '*OneDrive*') {
    Warn "The project is inside OneDrive, whose syncing can lock build files. A folder like C:\src\$ProjectSlug is more reliable."
}
try {
    $drive = (Get-Item $Root).PSDrive
    if ($drive -and $drive.Free) {
        $freeGb = [math]::Floor($drive.Free / 1GB)
        if ($freeGb -lt $NeedGb) { Fail "Only $freeGb GB free on drive $($drive.Name):. This build needs about $NeedGb GB (Android SDK, Gradle caches and build output)." }
        Ok "$freeGb GB free on drive $($drive.Name):"
    }
} catch { Warn "Could not check free disk space: $($_.Exception.Message)" }

# Native builds write deep paths; Windows limits paths to 260 characters unless long paths are on.
$longPaths = (Get-ItemProperty 'HKLM:\SYSTEM\CurrentControlSet\Control\FileSystem' -Name LongPathsEnabled -ErrorAction SilentlyContinue).LongPathsEnabled
if ($longPaths -ne 1 -and $Root.Length -gt 40) {
    Warn ("Windows long paths are off and this folder path is $($Root.Length) characters long.`n" +
        "      The native (NDK) build can fail with 'path too long'. Move the folder to something short like C:\src\cortexboard,`n" +
        "      or turn on long paths (admin PowerShell): Set-ItemProperty HKLM:\SYSTEM\CurrentControlSet\Control\FileSystem LongPathsEnabled 1")
}
$LlamaTag = 'b11549'
$m = Select-String -Path (Join-Path $Root 'app\build.gradle.kts') -Pattern '^val llamaTag = "([^"]+)"' | Select-Object -First 1
if ($m) { $LlamaTag = $m.Matches[0].Groups[1].Value }
$Asset = Join-Path $Root 'app\src\main\assets\models\model.gguf'
if ($PSBoundParameters.ContainsKey('ModelUrl')) { $BundleModel = $true }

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
    foreach ($base in @("$env:ProgramFiles\Eclipse Adoptium", "$env:ProgramFiles\Java", "$env:ProgramFiles\Microsoft", "$env:ProgramFiles\Zulu")) {
        if (Test-Path $base) { $candidates += (Get-ChildItem $base -Directory | ForEach-Object FullName) }
    }
    foreach ($dir in $candidates) {
        if (-not $dir) { continue }
        $major = Get-JavaMajor (Join-Path $dir 'bin\java.exe')
        # Projects with a Gradle toolchain need exactly that JDK; others accept newer ones.
        if (($JdkExact -and $major -eq $JdkMajor) -or (-not $JdkExact -and $major -ge $JdkMajor)) { return $dir }
    }
    return $null
}

$JdkHome = Find-Jdk
if ($JdkHome) {
    Ok "JDK at $JdkHome"
} elseif ($CheckOnly) {
    Warn "No suitable JDK $JdkMajor found. A build would download a portable Temurin $JdkMajor into .tools\jdk."
} else {
    Log "No suitable JDK $JdkMajor found. Downloading portable Temurin $JdkMajor into .tools\jdk"
    $tmp = Join-Path ([IO.Path]::GetTempPath()) ("$ProjectSlug-jdk-" + [guid]::NewGuid())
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
    Ok "JDK at $JdkHome"
}
if ($JdkHome) {
    $env:JAVA_HOME = $JdkHome
    $env:Path = "$JdkHome\bin;$env:Path"
}

# ---- 2. Android SDK ----------------------------------------------------------
$Sdk = $env:ANDROID_HOME
if (-not $Sdk) { $Sdk = $env:ANDROID_SDK_ROOT }
if (-not $Sdk -and (Test-Path 'local.properties')) {
    $line = Get-Content 'local.properties' | Where-Object { $_ -like 'sdk.dir=*' } | Select-Object -First 1
    if ($line) { $Sdk = ConvertFrom-PropertiesValue $line.Substring(8) }
}
if (-not $Sdk) { $Sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if ($Sdk -match ' ') { Warn "The Android SDK path has a space ($Sdk). The NDK and CMake can fail on such paths; set ANDROID_HOME to a path without spaces if the build fails." }
New-Item -ItemType Directory -Path $Sdk -Force | Out-Null
$Sdk = (Resolve-Path $Sdk).Path
$env:ANDROID_HOME = $Sdk
Ok "Android SDK at $Sdk"

$SdkManager = Join-Path $Sdk 'cmdline-tools\latest\bin\sdkmanager.bat'
if (-not (Test-Path $SdkManager)) {
    if ($CheckOnly) {
        Warn "Android command-line tools are not installed. A build would download them from Google."
    } else {
        Log "Android command-line tools not found. Downloading them from Google"
        $tmp = Join-Path ([IO.Path]::GetTempPath()) ("$ProjectSlug-clt-" + [guid]::NewGuid())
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
}

# ---- 3. SDK packages ---------------------------------------------------------
$licensed = Test-Path (Join-Path $Sdk 'licenses\android-sdk-license')
$missing = @()
foreach ($p in $SdkPackages) {
    $dir = Join-Path $Sdk ($p -replace ';', '\')
    if (-not (Test-Path $dir)) { $missing += $p }
}
if ($CheckOnly) {
    if ($licensed) { Ok "Android SDK licenses accepted" } else { Warn "Android SDK licenses not accepted yet (run with -AcceptLicenses)" }
    if ($missing.Count -gt 0) { Warn "SDK packages a build would install: $($missing -join ', ')" } else { Ok "SDK packages installed" }
}

if (-not $CheckOnly) {
    if ($AcceptLicenses) {
        Log "Accepting Android SDK licenses (-AcceptLicenses)"
        $yes = (1..30 | ForEach-Object { 'y' }) -join "`n"
        $yes | & $SdkManager "--sdk_root=$Sdk" --licenses | Out-Null
    } elseif (-not $licensed) {
        Fail ("The Android SDK licenses haven't been accepted on this computer yet.`n" +
            "       Read and accept them with:  `"$SdkManager`" --sdk_root=`"$Sdk`" --licenses`n" +
            "       or run this script again with -AcceptLicenses to accept them all.")
    }
    if ($missing.Count -gt 0) {
        Log "Installing SDK packages: $($missing -join ', ')"
        Run $SdkManager (@("--sdk_root=$Sdk") + $missing)
    } else {
        Ok "SDK packages already installed"
    }
}

# Runs gradlew, mirroring all output to build-logs\. Gradle prints warnings on stderr; with
# 'Stop' PowerShell 5.1 would turn the first one into a fatal error, so this call uses 'Continue'
# and turns every line into plain text before it is shown and logged.
function Invoke-Gradle([string[]]$gradleArgs) {
    $logDir = Join-Path $Root 'build-logs'
    New-Item -ItemType Directory -Path $logDir -Force | Out-Null
    $log = Join-Path $logDir ("build-" + (Get-Date -Format 'yyyyMMdd-HHmmss') + ".log")
    $gradlew = Join-Path $Root 'gradlew.bat'
    if (-not (Test-Path $gradlew)) { Fail "gradlew.bat is missing from $Root. Get a fresh copy of the repository." }
    Log "Running gradlew $($gradleArgs -join ' ')"
    Log "Full log: $log"
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        & $gradlew @gradleArgs 2>&1 | ForEach-Object { "$_" } | Tee-Object -FilePath $log
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previous
    }
    if ($code -ne 0) {
        Write-Host ""
        Write-Host "---- Most likely cause (from the log) ----" -ForegroundColor Red
        Select-String -Path $log -Pattern 'What went wrong', 'error:', '^e: ', 'Could not resolve', 'CMake Error', 'SDK location not found', 'License' -Context 0, 2 |
            Select-Object -First 8 | ForEach-Object {
                Write-Host $_.Line -ForegroundColor Red
                $_.Context.PostContext | ForEach-Object { Write-Host $_ -ForegroundColor Red }
            }
        Fail "The Gradle build failed (exit code $code). The full log is $log"
    }
}

function Write-Apk($apkPath, $outName) {
    New-Item -ItemType Directory -Path (Join-Path $Root 'dist') -Force | Out-Null
    $out = Join-Path $Root "dist\$outName"
    Copy-Item $apkPath $out -Force
    $hash = (Get-FileHash $out -Algorithm SHA256).Hash.ToLower()
    Set-Content -Path "$out.sha256" -Value "$hash  $outName" -Encoding ASCII
    $sizeMb = [math]::Round((Get-Item $out).Length / 1MB, 1)
    Write-Host ""
    Write-Host "APK ready ($sizeMb MB):" -ForegroundColor Green
    Write-Host "  $out" -ForegroundColor Green
    Write-Host "  SHA-256 $hash"
    return $out
}

function Install-Apk($apkPath) {
    $adb = Join-Path $Sdk 'platform-tools\adb.exe'
    if (-not (Test-Path $adb)) { Fail "adb was not found at $adb." }
    cmd /c "`"$adb`" get-state >nul 2>&1"
    if ($LASTEXITCODE -ne 0) { Fail "No phone found by adb. Plug it in with USB debugging on and accept the prompt on the phone." }
    Log "Installing on the connected phone"
    Run $adb @('install', '-r', $apkPath)
}

# ---- 4. llama.cpp --------------------------------------------------------------
$llama = Join-Path $Root 'third_party\llama.cpp'
$stampFile = Join-Path $llama '.cortex-tag'
$haveTag = ''
if (Test-Path $stampFile) { $haveTag = (Get-Content $stampFile -Raw).Trim() }
elseif (Test-Path (Join-Path $llama '.git')) {
    # cmd /c keeps git's stderr from becoming a terminating error under PowerShell 5.1.
    $haveTag = (cmd /c "git -C `"$llama`" describe --tags --exact-match 2>nul")
}
$git = Get-Command git -ErrorAction SilentlyContinue
if ($CheckOnly) {
    if ($haveTag -eq $LlamaTag) { Ok "llama.cpp $LlamaTag present" } else { Warn "llama.cpp $LlamaTag not present; a build would fetch it" }
    if ($git) { Ok "git found" } else { Warn "git not found; a build would download llama.cpp as a zip instead" }
    Write-Host ""
    Log "Check finished. Nothing was downloaded or built. Run without -CheckOnly to build."
    exit 0
}
if ($haveTag -ne $LlamaTag) {
    # A checkout this script didn't make may hold your own work: keep it beside the new one.
    if ((Test-Path $llama) -and -not (Test-Path $stampFile)) {
        $backup = "$llama.backup-" + (Get-Date -Format 'yyyyMMdd-HHmmss')
        Move-Item $llama $backup
        Warn "third_party\llama.cpp was not at $LlamaTag. It was moved to $backup (nothing deleted)."
    }
    $partial = "$llama.partial"
    if (Test-Path $partial) { Remove-Item $partial -Recurse -Force }
    New-Item -ItemType Directory -Path (Join-Path $Root 'third_party') -Force | Out-Null
    if ($git) {
        Log "Fetching llama.cpp $LlamaTag with git"
        Run 'git' @('-c', 'core.longpaths=true', 'clone', '--depth', '1', '--branch', $LlamaTag, 'https://github.com/ggml-org/llama.cpp.git', $partial)
    } else {
        Log "git not found: downloading llama.cpp $LlamaTag as a zip"
        $tmp = Join-Path ([IO.Path]::GetTempPath()) ("cortex-llama-" + [guid]::NewGuid())
        New-Item -ItemType Directory -Path $tmp | Out-Null
        Download "https://github.com/ggml-org/llama.cpp/archive/refs/tags/$LlamaTag.zip" (Join-Path $tmp 'llama.zip')
        Expand-Archive -Path (Join-Path $tmp 'llama.zip') -DestinationPath (Join-Path $tmp 'x') -Force
        $src = Get-ChildItem (Join-Path $tmp 'x') -Directory | Select-Object -First 1
        Move-Item $src.FullName $partial
        Remove-Item $tmp -Recurse -Force
    }
    if (-not (Test-Path (Join-Path $partial 'CMakeLists.txt'))) { Fail "The llama.cpp download looks incomplete (no CMakeLists.txt in $partial)." }
    Set-Content -Path (Join-Path $partial '.cortex-tag') -Value $LlamaTag -Encoding ASCII
    if (Test-Path $llama) { Remove-Item $llama -Recurse -Force }
    Move-Item $partial $llama
    Ok "llama.cpp $LlamaTag ready"
} else {
    Ok "llama.cpp $LlamaTag already present"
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
        Ok "Model already downloaded"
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
    $buildModelName = 'none'
    $flavor = 'lite'
}

# ---- 6. Build ----------------------------------------------------------------
Set-Content -Path 'local.properties' -Value ("sdk.dir=" + (ConvertTo-PropertiesValue $Sdk)) -Encoding ASCII
$version = (Get-Content (Join-Path $Root 'VERSION') -Raw).Trim()
$versionCode = [int]([DateTimeOffset]::UtcNow.ToUnixTimeSeconds() / 10)

$tasks = @()
if ($Clean) { $tasks += 'clean' }
if (-not $SkipTests) { $tasks += 'testReleaseUnitTest' }
$tasks += 'assembleRelease'
try {
    # A lite APK must not pick up weights left over from an earlier bundled build. Parking happens
    # inside try so the model is always put back, whatever stops the build.
    if (-not $BundleModel -and (Test-Path $Asset)) {
        New-Item -ItemType Directory -Path (Join-Path $Root '.tools') -Force | Out-Null
        $parked = Join-Path $Root '.tools\model.gguf.parked'
        Move-Item $Asset $parked -Force
        Log "Lite build: set aside the bundled model for this build"
    }
    Invoke-Gradle ($tasks + @('--console=plain', "-PmodelName=$buildModelName", "-PmodelUrl=$ModelUrl",
        "-PversionName=$version-local", "-PversionCode=$versionCode"))
} finally {
    if ($parked -and (Test-Path $parked)) { Move-Item $parked $Asset -Force }
}

# ---- 7. Output ---------------------------------------------------------------
$apk = Join-Path $Root 'app\build\outputs\apk\release\app-release.apk'
if (-not (Test-Path $apk)) { Fail "Build finished but $apk was not found." }
$out = Write-Apk $apk "CortexBoard-$version-local-$flavor.apk"
if (-not $env:CB_KEYSTORE_PATH) { Warn "Signed with this computer's debug key. Set CB_KEYSTORE_* to sign with your release key." }
if ($Install) { Install-Apk $out } else {
    Write-Host "  Install it: copy it to your phone, or run build.cmd -Install with the phone plugged in."
}
