param([string]$Directory = (Join-Path $PSScriptRoot '../external'))
$ErrorActionPreference = 'Stop'
$repositories = @(
    @{ Name = 'LibRaw'; Url = 'https://github.com/LibRaw/LibRaw.git'; Commit = 'b94e53da2e0a0a9ea9f5d0b003f1b72a298520c3' },
    @{ Name = 'libjpeg-turbo'; Url = 'https://github.com/libjpeg-turbo/libjpeg-turbo.git'; Commit = '7723f50f3f66b9da74376e6d8badb6162464212c' },
    @{ Name = 'libtiff'; Url = 'https://github.com/libsdl-org/libtiff.git'; Commit = 'd01a94be176f5f6a87f7ee1c0b32e65416aa2b4d' },
    @{ Name = 'libpng'; Url = 'https://github.com/pnggroup/libpng.git'; Commit = 'd5515b5b8be3901aac04e5bd8bd5c89f287bcd33' },
    @{ Name = 'Little-CMS'; Url = 'https://github.com/mm2/Little-CMS.git'; Commit = '5fc56f3e989041e2e6d31cc6110839aa888ada5b' },
    @{ Name = 'stb'; Url = 'https://github.com/nothings/stb.git'; Commit = '6b5799bae8a1fe3792691ef4b72ae26434c3e799' },
    @{ Name = 'openjpeg'; Url = 'https://github.com/uclouvain/openjpeg.git'; Commit = '8314119b067c0fc77834731168daaebd379fdb12' },
    @{ Name = 'libjxl'; Url = 'https://github.com/libjxl/libjxl.git'; Commit = 'a7a9c787341cf703dede03c2009fa460cae5e5df' }
)
New-Item -ItemType Directory -Path $Directory -Force | Out-Null
foreach ($dependency in $repositories) {
    $path = Join-Path $Directory $dependency.Name
    if (-not (Test-Path $path)) {
        git init $path
        if ($LASTEXITCODE -ne 0) { throw "Cannot initialize $path" }
        git -C $path remote add origin $dependency.Url
        if ($LASTEXITCODE -ne 0) { throw "Cannot configure upstream $($dependency.Name)" }
        git -C $path fetch --depth 1 origin $dependency.Commit
        if ($LASTEXITCODE -ne 0) { throw "Cannot fetch $($dependency.Name)" }
        git -C $path checkout --detach FETCH_HEAD
        if ($LASTEXITCODE -ne 0) { throw "Cannot check out $($dependency.Name)" }
    }
    $actual = git -C $path rev-parse HEAD
    if ($LASTEXITCODE -ne 0 -or $actual -ne $dependency.Commit) {
        throw "Unexpected Git revision in $path"
    }
}

$jxl = Join-Path $Directory 'libjxl'
git -C $jxl submodule update --init --depth 1 third_party/highway third_party/brotli third_party/skcms
if ($LASTEXITCODE -ne 0) { throw 'Cannot fetch libjxl decoder dependencies' }
