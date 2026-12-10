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

if (Test-Path -LiteralPath $OutZip) { Remove-Item -LiteralPath $OutZip -Force }
Compress-Archive -Path $stageRoot -DestinationPath $OutZip -CompressionLevel Optimal

Remove-Item -LiteralPath $stage -Recurse -Force

"已打包源码条目: $count"
"输出: $OutZip"
