; Phormi for Windows -- the installer.
;
; This file is the difference between "a build artifact somebody has to find" and "an application
; that is installed on this laptop". It is compiled by Inno Setup, which the Windows runner image
; already carries, into PhormiDesktop-Setup.exe in ../dist.
;
; The decisions in here, and why each one is the way it is:
;
; PrivilegesRequired=lowest
;     Installs per-user, into %LOCALAPPDATA%\Programs\Phormi, with no UAC prompt. A browser that
;     cannot be installed by whoever is sitting at the laptop is not installed by them. Windows
;     still lists it under Settings > Apps, still gives it a Start Menu entry and still registers
;     an uninstaller, which is the part that makes it an application rather than a copied file.
;     PrivilegesRequiredOverridesAllowed=dialog leaves the choice to anyone who does want it in
;     Program Files for every account on the machine.
;
; The WebView2 bootstrapper is a required file, not an optional one
;     This browser renders through the operating system's webview, the same way the phone renders
;     through Android WebView, and it deliberately carries no engine of its own. On a machine that
;     has no WebView2 runtime that decision has to be paid for at install time, so the installer
;     checks for the runtime and runs Microsoft's Evergreen bootstrapper when it is missing. The
;     [Files] entry below is not conditional: compiling without the bootstrapper fails rather than
;     quietly producing an installer that can leave the product unable to draw a page. The
;     bootstrapper is Microsoft's, downloaded and signature-checked by the workflow, and it needs
;     network access on the installing machine -- that is a real requirement and it is written down
;     here rather than discovered on somebody's laptop.
;
; [UninstallDelete] is empty on purpose
;     The environments, saved pages and settings this app writes live in %APPDATA%\Phormi, which is
;     the user's data and not the program's. An uninstaller that takes it along has not uninstalled
;     anything, it has deleted things nobody asked it to delete. Reinstalling must find them.
;
; MinVersion=10.0
;     Microsoft ended WebView2 runtime support for Windows 7 and 8 in January 2023, so on those
;     versions there is no renderer for this app to use and installing it would install a window
;     that cannot draw. Refusing at the installer is the honest place to refuse.

#define MyAppName "Phormi"
#define MyAppExeName "PhormiDesktop.exe"
#define MySetupExeName "PhormiDesktop-Setup.exe"
#define MyAppPublisher "Phormi"
#define MyAppURL "https://github.com/Emmanuel001afk/phormi-android"
#define WebView2ClientId "{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}"

; The version is given on the command line by the build, which reads it from
; phormi_desktop/version.py -- the same file the packaged program answers --version from. Taking it
; from anywhere else is how an installer ends up claiming one version while the program inside it
; claims another, and the uninstall entry would then disagree with both.
#ifndef AppVersion
  #error AppVersion must be passed as /DAppVersion=... from the build, which reads phormi_desktop/version.py. A version written by hand here is a version that can disagree with the program it installs.
#endif

[Setup]
; A fixed identifier, so an upgrade replaces this installation instead of sitting beside it.
AppId={{285BEC6A-AAD7-57BF-800C-9206EE3B2B57}
AppName={#MyAppName}
AppVersion={#AppVersion}
AppVerName={#MyAppName} {#AppVersion}
AppPublisher={#MyAppPublisher}
AppSupportURL={#MyAppURL}
AppUpdatesURL={#MyAppURL}/releases/latest
DefaultDirName={autopf}\{#MyAppName}
DefaultGroupName={#MyAppName}
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
MinVersion=10.0
ArchitecturesInstallIn64BitMode=x64compatible
OutputDir=..\dist
OutputBaseFilename=PhormiDesktop-Setup
SetupIconFile=..\assets\phormi.ico
UninstallDisplayName={#MyAppName}
UninstallDisplayIcon={app}\{#MyAppExeName}
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
CloseApplications=yes
; So that a failed install on somebody's laptop can be explained from a file they can send.
SetupLogging=yes
VersionInfoVersion={#AppVersion}
VersionInfoProductVersion={#AppVersion}
VersionInfoDescription={#MyAppName} installer
VersionInfoProductName={#MyAppName}
VersionInfoCompany={#MyAppPublisher}
ShowLanguageDialog=no
ChangesAssociations=yes

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"

[Files]
Source: "..\dist\{#MyAppExeName}"; DestDir: "{app}"; Flags: ignoreversion
; Microsoft's Evergreen bootstrapper. It is small because it fetches the runtime itself, which is
; why the installing machine needs network access -- carrying the 150 MB standalone runtime inside
; this installer would make every download of a 13 MB browser a 160 MB one.
Source: "WebView2\MicrosoftEdgeWebview2Setup.exe"; DestDir: "{tmp}"; Flags: deleteafterinstall

[Registry]
; Register only HTTP(S), which the browser can actually open. Never change UserChoice: Windows
; asks the user to choose their default. HKA selects HKCU for a per-user install and HKLM for
; an all-users install. Only Phormi-owned values and keys are removed by the uninstaller.
Root: HKA; Subkey: "Software\RegisteredApplications"; ValueType: string; ValueName: "Phormi"; ValueData: "Software\Clients\StartMenuInternet\Phormi\Capabilities"; Flags: uninsdeletevalue
Root: HKA; Subkey: "Software\Clients\StartMenuInternet\Phormi"; ValueType: string; ValueData: "Phormi"; Flags: uninsdeletekey
Root: HKA; Subkey: "Software\Clients\StartMenuInternet\Phormi\DefaultIcon"; ValueType: string; ValueData: "{app}\{#MyAppExeName},0"
Root: HKA; Subkey: "Software\Clients\StartMenuInternet\Phormi\shell\open\command"; ValueType: string; ValueData: """{app}\{#MyAppExeName}"""
Root: HKA; Subkey: "Software\Clients\StartMenuInternet\Phormi\Capabilities"; ValueType: string; ValueName: "ApplicationName"; ValueData: "Phormi"
Root: HKA; Subkey: "Software\Clients\StartMenuInternet\Phormi\Capabilities"; ValueType: string; ValueName: "ApplicationDescription"; ValueData: "Phormi web browser"
Root: HKA; Subkey: "Software\Clients\StartMenuInternet\Phormi\Capabilities"; ValueType: string; ValueName: "ApplicationIcon"; ValueData: "{app}\{#MyAppExeName},0"
Root: HKA; Subkey: "Software\Clients\StartMenuInternet\Phormi\Capabilities\Startmenu"; ValueType: string; ValueName: "StartMenuInternet"; ValueData: "Phormi"
Root: HKA; Subkey: "Software\Clients\StartMenuInternet\Phormi\Capabilities\URLAssociations"; ValueType: string; ValueName: "http"; ValueData: "Phormi.Url"
Root: HKA; Subkey: "Software\Clients\StartMenuInternet\Phormi\Capabilities\URLAssociations"; ValueType: string; ValueName: "https"; ValueData: "Phormi.Url"
Root: HKA; Subkey: "Software\Classes\Phormi.Url"; ValueType: string; ValueData: "Phormi web link"; Flags: uninsdeletekey
Root: HKA; Subkey: "Software\Classes\Phormi.Url"; ValueType: string; ValueName: "URL Protocol"; ValueData: ""
Root: HKA; Subkey: "Software\Classes\Phormi.Url\DefaultIcon"; ValueType: string; ValueData: "{app}\{#MyAppExeName},0"
Root: HKA; Subkey: "Software\Classes\Phormi.Url\shell\open\command"; ValueType: string; ValueData: """{app}\{#MyAppExeName}"" --open-web-link ""%1"""

[Icons]
; The Start Menu entry is the thing that makes this an installed application: it is where a person
; looks for a program they installed, and a program with no entry there is one they have to remember
; a path to. It goes at the top level of the Start Menu rather than into a folder of the product's
; own, because that is where a browser belongs -- Chrome, Edge and Firefox each put one shortcut
; there. A folder named after a product that is one application is one more click between a person
; and the thing they installed. The smoke in build_installer.py looks for it in exactly this place.
Name: "{autoprograms}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"
Name: "{autoprograms}\{cm:UninstallProgram,{#MyAppName}}"; Filename: "{uninstallexe}"
Name: "{autodesktop}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"; Tasks: desktopicon

[Run]
; Only when the runtime is genuinely absent, and never left running in the background: an installer
; that reports success while the renderer is still being fetched hands the user a window that draws
; nothing, which is the exact failure this browser was reported for.
Filename: "{tmp}\MicrosoftEdgeWebview2Setup.exe"; Parameters: "/silent /install"; \
  StatusMsg: "Installing the WebView2 runtime, which is the renderer this browser uses"; \
  Check: WebView2IsMissing; Flags: waituntilterminated
Filename: "{app}\{#MyAppExeName}"; Description: "{cm:LaunchProgram,{#MyAppName}}"; \
  Flags: nowait postinstall skipifsilent

[Code]
// '' when this machine has no WebView2 runtime, and the runtime's version when it does.
//
// Both views are read: the runtime is machine-wide under the 32-bit registry path when Edge or any
// other app installed it, and per-user under HKCU when it did not. Checking only one is how an
// installer comes to fetch a runtime that is already there, or to skip fetching one that is not.
function WebView2Version: string;
var
  found: string;
begin
  Result := '';
  if RegQueryStringValue(HKLM,
     'SOFTWARE\WOW6432Node\Microsoft\EdgeUpdate\Clients\{#WebView2ClientId}', 'pv', found) and
     (found <> '') and (found <> '0.0.0.0') then
    Result := found
  else if RegQueryStringValue(HKCU,
          'SOFTWARE\Microsoft\EdgeUpdate\Clients\{#WebView2ClientId}', 'pv', found) and
          (found <> '') and (found <> '0.0.0.0') then
    Result := found;
end;

function WebView2IsMissing: Boolean;
begin
  Result := WebView2Version = '';
end;

procedure CurStepChanged(CurStep: TSetupStep);
begin
  if CurStep = ssPostInstall then
  begin
    if WebView2IsMissing then
    begin
      Log('WebView2 runtime is still absent after the bootstrapper ran.');
      // Suppressible, so a silent install logs this instead of putting a dialog on a machine
      // where nobody is watching to dismiss it.
      SuppressibleMsgBox(
        'Phormi is installed, but this machine still has no WebView2 runtime, which is what draws ' +
        'every page. Windows 11 and an up-to-date Windows 10 have it; if this one does not, ' +
        'install it from Microsoft and Phormi will work. Nothing else is missing.',
        mbError, MB_OK, IDOK);
    end
    else
      Log('WebView2 runtime present: ' + WebView2Version);
  end;
end;
