param([string]$Directory = (Join-Path $PSScriptRoot '../external'))
$ErrorActionPreference = 'Stop'
$repositories = @(
    @{ Name = 'LibRaw'; Url = 'https://github.com/LibRaw/LibRaw.git'; Commit = 'b94e53da2e0a0a9ea9f5d0b003f1b72a298520c3' },
    @{ Name = 'libjpeg-turbo'; Url = 'https://github.com/libjpeg-turbo/libjpeg-turbo.git'; Commit = '7723f50f3f66b9da74376e6d8badb6162464212c' }
)
New-Item -ItemType Directory -Path $Directory -Force | Out-Null
foreach ($dependency in $repositories) {
    $path = Join-Path $Directory $dependency.Name
    if (-not (Test-Path $path)) {
        git init $path
        if ($LASTEXITCODE -ne 0) { throw "Cannot initialize $path" }
        git -C $path fetch --depth 1 $dependency.Url $dependency.Commit
        if ($LASTEXITCODE -ne 0) { throw "Cannot fetch $($dependency.Name)" }
        git -C $path checkout --detach FETCH_HEAD
        if ($LASTEXITCODE -ne 0) { throw "Cannot check out $($dependency.Name)" }
    }
    $actual = git -C $path rev-parse HEAD
    if ($LASTEXITCODE -ne 0 -or $actual -ne $dependency.Commit) {
        throw "Unexpected Git revision in $path"
    }
}
