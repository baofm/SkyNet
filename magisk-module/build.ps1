# Package SkyNet Trust & CA Helper into a flashable Magisk / KernelSU / APatch zip
# Enforces Unix LF line endings for all shell scripts and config files.

$ErrorActionPreference = "Stop"

$ModuleRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$DistDir = Join-Path $ModuleRoot "dist"
$StagingDir = Join-Path $DistDir "_staging"
$OutputZip = Join-Path $DistDir "skynet-trust-magisk.zip"

if (Test-Path $StagingDir) { Remove-Item -Recurse -Force $StagingDir }
if (Test-Path $OutputZip) { Remove-Item -Force $OutputZip }
New-Item -ItemType Directory -Force -Path $StagingDir | Out-Null

$IncludeItems = @(
    "META-INF",
    "common",
    "config",
    "system",
    "module.prop",
    "customize.sh",
    "post-fs-data.sh",
    "service.sh",
    "sync_now.sh",
    "uninstall.sh"
)

foreach ($item in $IncludeItems) {
    $src = Join-Path $ModuleRoot $item
    if (Test-Path $src) {
        Copy-Item -Path $src -Destination (Join-Path $StagingDir $item) -Recurse -Force
    }
}

# Normalize text/script files in staging directory to LF (\n) without UTF-8 BOM
$TextExtensions = @(".sh", ".prop", ".default", ".placeholder")
$TextNames = @("update-binary", "updater-script")
$Utf8NoBom = New-Object System.Text.UTF8Encoding($false)

Get-ChildItem -Path $StagingDir -Recurse -File | ForEach-Object {
    if ($TextExtensions -contains $_.Extension -or $TextNames -contains $_.Name) {
        $content = [System.IO.File]::ReadAllText($_.FullName)
        $lfContent = $content -replace "`r`n", "`n"
        [System.IO.File]::WriteAllText($_.FullName, $lfContent, $Utf8NoBom)
    }
}

# Build zip with forward slashes (required by Android / Magisk unzip)
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$zip = [System.IO.Compression.ZipFile]::Open($OutputZip, [System.IO.Compression.ZipArchiveMode]::Create)
try {
    $stagingFull = (Resolve-Path $StagingDir).Path.TrimEnd('\')
    Get-ChildItem -Path $StagingDir -Recurse -File | ForEach-Object {
        $relPath = $_.FullName.Substring($stagingFull.Length + 1).Replace('\', '/')
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
            $zip,
            $_.FullName,
            $relPath,
            [System.IO.Compression.CompressionLevel]::Optimal
        ) | Out-Null
    }
} finally {
    $zip.Dispose()
}

Remove-Item -Recurse -Force $StagingDir
Write-Host "Built Magisk module zip: $OutputZip"
