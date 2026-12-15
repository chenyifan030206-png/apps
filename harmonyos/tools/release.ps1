# Build and inspect only. Do not upload, sign or modify persistent environment settings.
param([Parameter(Mandatory=$true)][string]$DevEco)
$ErrorActionPreference = 'Stop'
$env:JAVA_HOME = Join-Path $DevEco "jbr"
$tools = Join-Path $DevEco "tools"
$env:DEVECO_SDK_HOME = Join-Path $DevEco "sdk"
$env:Path = "$env:JAVA_HOME\bin;$tools\node;$tools\ohpm\bin;$tools\hvigor\bin;$env:Path"
$node = Join-Path $tools "node\node.exe"
$ohpm = Join-Path $tools "ohpm\bin\ohpm.bat"
$hvigor = Join-Path $tools "hvigor\bin\hvigorw.js"
foreach ($path in @($node,$ohpm,$hvigor,$env:DEVECO_SDK_HOME,"$env:JAVA_HOME\bin\java.exe")) {
  if (!(Test-Path -LiteralPath $path)) { throw "Official DevEco tool not found: $path" }
}
Push-Location (Join-Path $PSScriptRoot "..")
try {
  python tools/fetch_deps.py
  if ($LASTEXITCODE) {throw "Dependency verification failed"}
  python tools/check.py
  if ($LASTEXITCODE) {throw "Source preflight failed"}
  & $ohpm install
  if ($LASTEXITCODE) {throw "ohpm install failed"}
  $start = Get-Date
  & $node $hvigor --mode project -p product=default -p buildMode=release assembleApp --no-daemon
  if ($LASTEXITCODE) {throw "Release build failed"}
  $packages = @(Get-ChildItem 'build/outputs/default' -Filter '*.app' -File -Recurse | Where-Object {$_.LastWriteTime -ge $start})
  if ($packages.Count -ne 1) {throw "Expected exactly one fresh .app. Inspect build output."}
  python tools/check.py $packages[0].FullName
  if ($LASTEXITCODE) {throw "Built package needs inspection"}
  Write-Host "Content inspected only. No signing or upload was requested by this helper."
} finally { Pop-Location }
