; 静默安装引擎：界面由 ui/ 画，这里只负责复制、快捷方式、注册表与卸载。
; AppVersion、SourceDir、UninstallerExe、OutputDir 由 :desktop:packageInstaller 传入。
#define AppName "墨哺"
#define AppExe AppName + ".exe"
#define AppUserModelId "MobWriter.App"

[Setup]
AppId=MobWriter
AppName={#AppName}
AppVersion={#AppVersion}
AppVerName={#AppName}
AppPublisher=MobWriter
VersionInfoVersion={#AppVersion}
DefaultDirName={localappdata}\Programs\MobWriter
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0.17763
Compression=lzma2/max
SolidCompression=yes
LZMAUseSeparateProcess=yes
CloseApplications=no
UsePreviousTasks=no
UninstallDisplayName={#AppName}
UninstallDisplayIcon={app}\{#AppExe}
OutputDir={#OutputDir}
OutputBaseFilename=engine
SetupIconFile=..\icons\windows.ico
SetupLogging=yes

[Tasks]
Name: "desktopicon"; Description: "桌面快捷方式"

[Files]
Source: "{#SourceDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "{#UninstallerExe}"; DestDir: "{app}"; DestName: "uninstall.exe"; Flags: ignoreversion

[Icons]
Name: "{userprograms}\{#AppName}"; Filename: "{app}\{#AppExe}"; AppUserModelID: "{#AppUserModelId}"
Name: "{userdesktop}\{#AppName}"; Filename: "{app}\{#AppExe}"; AppUserModelID: "{#AppUserModelId}"; Tasks: desktopicon

[Registry]
; 授权完成后浏览器用 mobwriter:// 跳回应用
Root: HKCU; Subkey: "Software\Classes\mobwriter"; ValueType: string; ValueData: "URL:{#AppName}"; Flags: uninsdeletekey
Root: HKCU; Subkey: "Software\Classes\mobwriter"; ValueType: string; ValueName: "URL Protocol"; ValueData: ""
Root: HKCU; Subkey: "Software\Classes\mobwriter\DefaultIcon"; ValueType: string; ValueData: """{app}\{#AppExe}"",0"
Root: HKCU; Subkey: "Software\Classes\mobwriter\shell\open\command"; ValueType: string; ValueData: """{app}\{#AppExe}"" ""%1"""

[Code]
{ jar 名带哈希，升级后删掉新 cfg 里不再引用的 }
procedure RemoveStaleJars;
var
  Found: TFindRec;
  Dir: String;
  Cfg: AnsiString;
begin
  Dir := ExpandConstant('{app}\app\');
  if not LoadStringFromFile(Dir + '{#AppName}.cfg', Cfg) then
    Exit;
  if FindFirst(Dir + '*.jar', Found) then
  try
    repeat
      if Pos('\' + Found.Name, String(Cfg)) = 0 then
        DeleteFile(Dir + Found.Name);
    until not FindNext(Found);
  finally
    FindClose(Found);
  end;
end;

procedure CurStepChanged(CurStep: TSetupStep);
begin
  if CurStep = ssPostInstall then
  begin
    RemoveStaleJars;
    { 系统设置里的「卸载」打开自绘界面；QuietUninstallString 仍是引擎自己的静默卸载 }
    RegWriteStringValue(HKCU, 'Software\Microsoft\Windows\CurrentVersion\Uninstall\MobWriter_is1',
      'UninstallString', '"' + ExpandConstant('{app}\uninstall.exe') + '"');
  end;
end;
