param(
    [Parameter(Mandatory)][string]$Apk,
    [string]$AndroidSdk = $env:ANDROID_HOME
)
$ErrorActionPreference = 'Stop'
$Apk = (Resolve-Path -LiteralPath $Apk).Path
if (-not $AndroidSdk) { throw 'Set ANDROID_HOME or pass -AndroidSdk.' }
$tools = Join-Path $AndroidSdk 'build-tools/35.0.0'
$readElf = Join-Path $AndroidSdk 'ndk/28.2.13676358/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-readelf.exe'

& (Join-Path $tools 'apksigner.bat') verify --verbose $Apk
if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed' }
& (Join-Path $tools 'zipalign.exe') -c -P 16 4 $Apk
if ($LASTEXITCODE -ne 0) { throw 'APK ZIP alignment verification failed' }

Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [IO.Compression.ZipFile]::OpenRead($Apk)
$scratch = Join-Path ([IO.Path]::GetTempPath()) ([IO.Path]::GetRandomFileName())
try {
    $libraries = @($archive.Entries | Where-Object FullName -Match '^lib/[^/]+/[^/]+\.so$')
    if ($libraries.Count -eq 0) { throw 'APK contains no native libraries' }
    foreach ($entry in $libraries) {
        [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $scratch, $true)
        $headers = & $readElf -lW $scratch
        if ($LASTEXITCODE -ne 0) { throw "Invalid ELF: $($entry.FullName)" }
        $segments = @($headers | Where-Object { $_ -match '^\s*LOAD\s+' })
        if ($segments.Count -eq 0) { throw "No LOAD segments: $($entry.FullName)" }
        foreach ($segment in $segments) {
            $alignment = ($segment.Trim() -split '\s+')[-1]
            if ($alignment -notmatch '^0x[0-9a-f]+$' -or [Convert]::ToInt64($alignment.Substring(2), 16) -lt 16384) {
                throw "ELF segment below 16 KiB: $($entry.FullName) | $segment"
            }
        }
        "ELF LOAD alignment verified: $($entry.FullName)"
    }
} finally {
    $archive.Dispose()
    if (Test-Path -LiteralPath $scratch) { Remove-Item -LiteralPath $scratch }
}
Get-FileHash -LiteralPath $Apk -Algorithm SHA256
