; Basilisk 7 installer (Inno Setup 6). Built by the workflow: iscc /DBuild=<number> installer.iss
#ifndef Build
  #define Build "0"
#endif
#define App "Basilisk 7"

[Setup]
; The AppId must never change: it is how an update finds the copy already installed.
AppId={{6C0B7A57-B451-4715-8B7C-0C0B7A5EED07}
AppName={#App}
AppVersion=1.0.{#Build}
AppVerName={#App} (build {#Build})
AppPublisher=Cobra
VersionInfoVersion=1.0.{#Build}.0
VersionInfoCompany=Cobra
VersionInfoDescription={#App} Setup
VersionInfoProductName={#App}
VersionInfoProductVersion=1.0.{#Build}.0
DefaultDirName={autopf}\{#App}
DisableDirPage=yes
DisableProgramGroupPage=yes
DisableReadyPage=yes
PrivilegesRequired=admin
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0
OutputDir=.
OutputBaseFilename=Basilisk7-Setup
SetupIconFile=icon.ico
UninstallDisplayIcon={app}\{#App}.exe
UninstallDisplayName={#App}
WizardStyle=modern
Compression=lzma2/max
SolidCompression=yes
CloseApplications=yes
RestartApplications=no

[Tasks]
Name: "desktopicon"; Description: "Put a shortcut on the desktop"

[InstallDelete]
; An update replaces the app's files outright, so nothing stale from an older build is left behind.
; Your library, settings and logs live in your user profile and are never touched.
Type: filesandordirs; Name: "{app}\_internal"

[Files]
Source: "dist\{#App}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{autoprograms}\{#App}"; Filename: "{app}\{#App}.exe"; AppUserModelID: "Cobra.Basilisk7"
Name: "{autodesktop}\{#App}"; Filename: "{app}\{#App}.exe"; AppUserModelID: "Cobra.Basilisk7"; Tasks: desktopicon

[Run]
Filename: "{app}\{#App}.exe"; Description: "Open {#App}"; Flags: nowait postinstall skipifsilent runasoriginaluser

[Registry]
; (only so that uninstalling removes the note below)
Root: HKCU; Subkey: "Software\Cobra\Basilisk 7"; Flags: dontcreatekey uninsdeletekey

[Code]
// Leaves a note saying where this installer file is, so the app can remove it the next time it opens.
// (An installer can't delete itself while it runs.) Not for silent installs.
procedure CurStepChanged(CurStep: TSetupStep);
begin
  if (CurStep = ssPostInstall) and not WizardSilent then
    RegWriteStringValue(HKEY_CURRENT_USER, 'Software\Cobra\Basilisk 7', 'Installer', ExpandConstant('{srcexe}'));
end;
