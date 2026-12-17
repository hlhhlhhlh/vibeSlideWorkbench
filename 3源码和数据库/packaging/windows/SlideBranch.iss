#ifndef AppVersion
  #define AppVersion "0.1.0"
#endif
#ifdef ElectronBuild
  #define ProductName "SlideBranch Electron"
  #define ProductId "SlideBranch.Workbench.Electron"
  #define InstallerName "SlideBranch-Electron-Setup-x64"
  #define InstallerDirectory "electron-installer"
#else
  #define ProductName "SlideBranch"
  #define ProductId "SlideBranch.Workbench"
  #define InstallerName "SlideBranch-Setup-x64"
  #define InstallerDirectory "windows-installer"
#endif
[Setup]
AppId={#ProductId}
AppName={#ProductName}
AppVersion={#AppVersion}
DefaultDirName={localappdata}\Programs\{#ProductName}
DefaultGroupName={#ProductName}
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputBaseFilename={#InstallerName}
OutputDir=..\..\target\{#InstallerDirectory}
Compression=lzma2
SolidCompression=yes
UninstallDisplayIcon={app}\SlideBranch.exe

[Files]
Source: "{#ImageDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\{#ProductName}"; Filename: "{app}\SlideBranch.exe"
Name: "{userdesktop}\{#ProductName}"; Filename: "{app}\SlideBranch.exe"

[Run]
Filename: "{app}\SlideBranch.exe"; Description: "Launch SlideBranch"; Flags: nowait postinstall skipifsilent
