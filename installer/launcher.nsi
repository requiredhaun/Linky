Unicode true
Name "Linky"
Icon "icons\icon.ico"
OutFile "target\release\Linky-Setup-Standalone.exe"
RequestExecutionLevel user
SilentInstall silent
SetCompress off
; The GNU build needs the WebView2 loader next to the executable at startup.
Section
  InitPluginsDir
  SetOutPath "$PLUGINSDIR"
  File "target\release\WebView2Loader.dll"
  File "target\release\linky-setup.exe"
  ExecWait '"$PLUGINSDIR\linky-setup.exe"' $0
  SetErrorLevel $0
SectionEnd
