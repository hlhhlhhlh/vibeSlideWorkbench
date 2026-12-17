@echo off
setlocal
cd /d "%~dp0.."
set "MVN=mvn.cmd"
if exist "..\..\.tools\apache-maven-3.10.3\bin\mvn.cmd" set "MVN=%CD%\..\..\.tools\apache-maven-3.10.3\bin\mvn.cmd"
echo [1/4] Checking the interface scripts...
where node.exe >nul 2>nul
if errorlevel 1 goto package
node.exe --check src\main\resources\web\starry.js
if errorlevel 1 goto failed
node.exe --check src\main\resources\web\app.js
if errorlevel 1 goto failed
:package
echo [2/4] Building SlideBranch...
call "%MVN%" package -DskipTests
if errorlevel 1 goto failed
echo [3/4] Checking embedded web files against the source...
powershell.exe -NoProfile -Command "$ErrorActionPreference='Stop'; Add-Type -AssemblyName System.IO.Compression.FileSystem; $zip=[IO.Compression.ZipFile]::OpenRead((Resolve-Path 'target\slidebranch.jar').Path); try { foreach($name in 'index.html','starry.js','app.css','app.js') { $entry=$zip.GetEntry('web/'+$name); if(!$entry){throw ('Missing '+$name)}; $stream=$entry.Open(); try { if((Get-FileHash -InputStream $stream).Hash -ne (Get-FileHash -LiteralPath ('src\main\resources\web\'+$name)).Hash){throw ('Mismatch: '+$name)} } finally {$stream.Dispose()}; Write-Host ('OK  '+$name) } } finally {$zip.Dispose()}"
if errorlevel 1 goto failed
echo [4/4] Checking the illustration resources...
powershell.exe -NoProfile -Command "$ErrorActionPreference='Stop'; Add-Type -AssemblyName System.IO.Compression.FileSystem; $zip=[IO.Compression.ZipFile]::OpenRead((Resolve-Path 'target\slidebranch.jar').Path); try { foreach($name in 'sunlit-studio.png.b64','journeys.png.b64') { $entry=$zip.GetEntry('web/'+$name); if(!$entry){throw ('Missing '+$name)}; $reader=[IO.StreamReader]::new($entry.Open()); try { $encoded=$reader.ReadToEnd() } finally { $reader.Dispose() }; $png=[Convert]::FromBase64String($encoded); $source=[Convert]::FromBase64String([IO.File]::ReadAllText((Resolve-Path ('src\main\resources\web\'+$name)).Path)); if([BitConverter]::ToString($png,0,8) -ne '89-50-4E-47-0D-0A-1A-0A' -or [Convert]::ToBase64String($png) -cne [Convert]::ToBase64String($source)){throw ('Invalid or outdated image: '+$name)}; Write-Host ('OK  '+$name) } } finally {$zip.Dispose()}"
if errorlevel 1 goto failed
echo Verified target\slidebranch.jar. Restart SlideBranch from your usual working directory.
pause
exit /b 0
:failed
echo Build or verification failed. Check the messages above and close any running copy before retrying.
pause
exit /b 1
