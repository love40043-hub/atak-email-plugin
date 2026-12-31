<#
  打包 TPP 源码干净归档（source-clean.zip）。

  从仓库根复制一份剔除敏感/机器产物/SDK 依赖的源码树，压成 zip：
  - 排除 .git / build / .gradle / IDE 文件、签名材料与口令、本机 local.properties、
    SDK 依赖（app/libs/atak-civ，TPP 机器自备）、临时素材与已有产物。
  - 保留 gradle wrapper、takdev 插件 jar、源码、资源、文档、图标生成脚本与 README。

  用法：
    pwsh -File tools\package-tpp.ps1 -OutZip D:\path\ATAK-Email-Plugin-0.1.0-civ-5.6.0-source-clean.zip
#>
param(
    [string]$OutZip = ''
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent (Split-Path -Parent $PSCommandPath)
$rootName = 'ATAK-Email-Plugin'

if (-not $OutZip) {
    $OutZip = Join-Path $repoRoot ("$rootName-source-clean.zip")
}

# 相对路径（含分隔符）前缀或文件名排除规则
$excludePrefix = @(
    '.git\', '.gradle\', 'build\', 'app\build\', '.idea\',
    'signing\',
    'app\libs\atak-civ\',
    '.takdev\aars\',
    'tools\icon_48_96.png', 'tools\icon_preview.png'
)
$excludeFile = @(
    'keystore.properties', 'keystore.properties.bak',
    'local.properties', 'plugin.properties'
)
$excludeExt = @('.apk', '.zip', '.bak', '.iml', '.log')

$stage = Join-Path $env:TEMP ("email-tpp-src-" + [guid]::NewGuid().ToString('N').Substring(0, 8))
$stageRoot = Join-Path $stage $rootName
New-Item -ItemType Directory -Force -Path $stageRoot | Out-Null

$count = 0
Get-ChildItem -LiteralPath $repoRoot -Recurse -File -Force | ForEach-Object {
    $rel = $_.FullName.Substring($repoRoot.Length + 1) -replace '\\', '\'
    $relNorm = $rel -replace '/', '\'

    $skip = $false
    foreach ($p in $excludePrefix) { if ($relNorm.StartsWith($p, [StringComparison]::OrdinalIgnoreCase)) { $skip = $true; break } }
    if (-not $skip -and ($excludeFile -contains $_.Name)) { $skip = $true }
    if (-not $skip -and ($excludeExt -contains $_.Extension.ToLowerInvariant())) { $skip = $true }
    if ($skip) { return }

    $dest = Join-Path $stageRoot $relNorm
    $destDir = Split-Path -Parent $dest
    New-Item -ItemType Directory -Force -Path $destDir | Out-Null
    Copy-Item -LiteralPath $_.FullName -Destination $dest -Force
    $count++
}


# ---- 真实呼号守卫：源码包中出现受禁真实呼号（SHA-256 黑名单比对）就中止打包 ----
# 只允许 N0ABC 这类虚构示例呼号；第三方社区星历域名 *.cn 单独放行。
$bannedHashes = @(
    '3cff81d868df879e912cc765aaa443b3be191460d8ec25f00dbef1f9fb604d19',
    'b531de2485b8d9253bcbf8a0947e885ce9c2f62b3a9e31bee4e1745a6447a62b',
    'f4de713b6b51b372f2ef18ca9a7b2ae0fb6b98e2a5abdabd59ec55b1ceede27e',
    '7895968c696bbdfe16ea72c4aea760502aade68e04bd496664af3ed48f47e65b',
    'dbec216641847e2c87435961661084c49a4e4495dcba756e30a892f8d013ee3e',
    '422c28a8112fc56ac0d8d5501ff24d1987dbc106b9fe8a1613db99b1931fb0c5'
)
$tokenPattern = '(?i)(?<![A-Za-z0-9])[A-Z]{2}[0-9][A-Z]{3}(?![A-Za-z0-9])(?!\.cn)'
$sha256 = [System.Security.Cryptography.SHA256]::Create()
$callHits = New-Object System.Collections.Generic.List[string]
Get-ChildItem -LiteralPath $stageRoot -Recurse -File -Force | ForEach-Object {
    $file = $_
    try {
        $txt = [System.IO.File]::ReadAllText($file.FullName, [System.Text.Encoding]::UTF8)
    } catch { return }
    foreach ($m in [regex]::Matches($txt, $tokenPattern)) {
        $bytes = [System.Text.Encoding]::UTF8.GetBytes($m.Value.ToLowerInvariant())
        $hashBytes = $sha256.ComputeHash($bytes)
        $hash = ($hashBytes | ForEach-Object { $_.ToString('x2') }) -join ''
        if ($bannedHashes -contains $hash) {
            $callHits.Add($file.FullName.Substring($stageRoot.Length + 1))
            break
        }
    }
}
if ($callHits.Count -gt 0) {
    Remove-Item -LiteralPath $stage -Recurse -Force -ErrorAction SilentlyContinue
    throw ("源码中发现受禁的真实呼号，禁止打包：`n  " + (($callHits | Select-Object -Unique) -join "`n  "))
}

if (Test-Path -LiteralPath $OutZip) { Remove-Item -LiteralPath $OutZip -Force }
Compress-Archive -Path $stageRoot -DestinationPath $OutZip -CompressionLevel Optimal

Remove-Item -LiteralPath $stage -Recurse -Force

"已打包源码条目: $count"
"输出: $OutZip"
