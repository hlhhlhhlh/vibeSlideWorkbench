param([switch]$Portable)

$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '../..')
try {
    & mvn -B -ntp package
    if ($LASTEXITCODE -ne 0) {
        throw 'Maven build failed.'
    }

    $version = ([xml](Get-Content -Raw pom.xml)).project.version
    $electronVersion = '45.5.0'
    $archiveName = "electron-v$electronVersion-win32-x64.zip"
    $releaseUrl = "https://github.com/electron/electron/releases/download/v$electronVersion"
    $output = New-Item -ItemType Directory -Force -Path 'target'
    $cache = New-Item -ItemType Directory -Force -Path ".local-build/cache/electron/v$electronVersion"
    $checksumFile = Join-Path $cache.FullName 'SHASUMS256.txt'
    $archive = Join-Path $cache.FullName $archiveName

    if (!(Test-Path -LiteralPath $checksumFile)) {
        Invoke-WebRequest -Uri "$releaseUrl/SHASUMS256.txt" -OutFile "$checksumFile.part" -TimeoutSec 120
        Move-Item -LiteralPath "$checksumFile.part" -Destination $checksumFile
    }
    if (!(Test-Path -LiteralPath $archive)) {
        Invoke-WebRequest -Uri "$releaseUrl/$archiveName" -OutFile "$archive.part" -TimeoutSec 180
        Move-Item -LiteralPath "$archive.part" -Destination $archive
    }
    $checksum = Select-String -LiteralPath $checksumFile -Pattern ("^([0-9a-f]{64})\s+\*?" + [regex]::Escape($archiveName) + '$')
    if (!$checksum -or (Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash -ne $checksum.Matches[0].Groups[1].Value) {
        throw "Electron checksum verification failed. Check the cache in $($cache.FullName)."
    }

    $staging = New-Item -ItemType Directory -Force -Path '.local-build/staging'
    $buildRoot = New-Item -ItemType Directory -Path (Join-Path $staging.FullName ('electron-build-' + [guid]::NewGuid()))
    $image = Join-Path $buildRoot.FullName 'SlideBranch'
    Expand-Archive -LiteralPath $archive -DestinationPath $image
    Rename-Item -LiteralPath (Join-Path $image 'electron.exe') -NewName 'SlideBranch.exe'
    $crashReporter = Join-Path $image 'electron_wer.dll'
    if (Test-Path -LiteralPath $crashReporter) {
        Rename-Item -LiteralPath $crashReporter -NewName 'SlideBranch_wer.dll'
    }

    $resources = Join-Path $image 'resources'
    $appDirectory = New-Item -ItemType Directory -Path (Join-Path $resources 'app')
    $package = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'package.json') -Raw | ConvertFrom-Json
    $package | Add-Member -NotePropertyName version -NotePropertyValue $version
    [IO.File]::WriteAllText((Join-Path $appDirectory.FullName 'package.json'), ($package | ConvertTo-Json))
    $cloudUrl = $env:SLIDEBRANCH_CLOUD_URL
    if (!$cloudUrl) {
        $cloudUrl = $env:SLIDEBRANCH_CLOUD_ORIGIN
    }
    $allowHttp = 'false'
    if ($env:SLIDEBRANCH_CLOUD_ALLOW_HTTP -eq 'true') {
        $allowHttp = 'true'
    }
    [IO.File]::WriteAllLines((Join-Path $image 'slidebranch-cloud.env'), @(
        "SLIDEBRANCH_CLOUD_ORIGIN=$cloudUrl",
        "SLIDEBRANCH_CLOUD_ALLOW_HTTP=$allowHttp"
    ))
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'main.cjs') -Destination $appDirectory.FullName
    Copy-Item -LiteralPath 'target/slidebranch.jar' -Destination $resources
    Copy-Item -LiteralPath 'LICENSE' -Destination (Join-Path $appDirectory.FullName 'LICENSE')

    & "$env:JAVA_HOME/bin/jlink.exe" --no-header-files --no-man-pages --add-modules java.se,jdk.httpserver,jdk.crypto.ec,jdk.unsupported,jdk.charsets --output (Join-Path $resources 'runtime')
    if ($LASTEXITCODE -ne 0) {
        throw 'jlink failed.'
    }

    if ($Portable) {
        $zip = Join-Path $output.FullName 'SlideBranch-Electron-Windows-x64.zip'
        Compress-Archive -Path $image -DestinationPath $zip -Force
        Write-Host "Portable Electron app: $zip"
        return
    }

    $compiler = Get-Command ISCC.exe -ErrorAction SilentlyContinue
    $iscc = Join-Path ${env:ProgramFiles(x86)} 'Inno Setup 6/ISCC.exe'
    if ($compiler) {
        $iscc = $compiler.Source
    }
    if (!(Test-Path -LiteralPath $iscc)) {
        throw "Install Inno Setup 6 to build the setup EXE. The runnable application is at $image."
    }
    & $iscc "/DAppVersion=$version" "/DImageDir=$image" '/DElectronBuild' (Join-Path $PSScriptRoot '../windows/SlideBranch.iss')
    if ($LASTEXITCODE -ne 0) {
        throw 'Inno Setup failed.'
    }
    Write-Host 'Installer: target/electron-installer/SlideBranch-Electron-Setup-x64.exe'
} finally {
    Pop-Location
}
