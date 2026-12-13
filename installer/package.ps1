# Run after npm run build and cargo build --release in src-tauri.
param(
    [string]$Release = "$PSScriptRoot\..\src-tauri\target\release",
    [string]$MakeNSIS = "$env:LOCALAPPDATA\tauri\NSIS-3.13\makensis.exe"
)
$ErrorActionPreference = 'Stop'
Push-Location $PSScriptRoot
try {
    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $archive = [System.IO.Compression.ZipArchive]::new(
        [System.IO.File]::Create("$PSScriptRoot\payload.zip"),
        [System.IO.Compression.ZipArchiveMode]::Create)
    try {
        $items = @(Get-Item "$Release\linky.exe","$Release\WebView2Loader.dll")
        $items += Get-ChildItem "$PSScriptRoot\..\bin\*" -File -Include '*.exe','*.dll'
        foreach ($file in $items) {
            $name = if ($file.Name -ieq 'Linky.exe') {
                'Linky.exe'
            } elseif ($file.Name -eq 'WebView2Loader.dll') {
                $file.Name
            } else {
                "bin/$($file.Name)"
            }
            [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
                $archive, $file.FullName, $name, [System.IO.Compression.CompressionLevel]::Optimal)
        }
    } finally {
        $archive.Dispose()
    }
    cargo test --release --locked
    if ($LASTEXITCODE) {throw 'Installer tests failed'}
    cargo build --release --locked
    if ($LASTEXITCODE) {throw 'Installer build failed'}
    & $MakeNSIS /V2 launcher.nsi
    if ($LASTEXITCODE) {throw 'Standalone packaging failed'}
    Get-Item .\target\release\Linky-Setup-Standalone.exe
} finally {
    Pop-Location
}
