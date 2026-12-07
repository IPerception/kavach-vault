<#
.SYNOPSIS
    Backs up the Kavach data directory to a timestamped, verified zip.

.DESCRIPTION
    Copies everything in one profile's data directory (~/.kavach/profiles/<name>),
    subfolders included - kavach.db plus any -wal/-shm files, the encrypted
    documents (documents\*.kvdoc, and documents\orphaned\ if present),
    profile.properties and backup-destination.txt - into
    kavach-backup-<yyyyMMdd-HHmmss>.zip in the destination folder.
    Other profiles are never copied, and neither is the shared localhost TLS
    certificate in ~/.kavach (kavach.p12, tls.key): Kavach makes a new one if
    it is missing.

    Safety rules:
      * Refuses to run while Kavach is running. The database uses SQLite WAL
        mode, so a copy taken while the app is writing can be inconsistent.
        Close Kavach (tray -> Exit, or close its console window) first.
      * Writes MANIFEST.sha256 inside the zip (paths relative to the data
        directory, with forward slashes), then re-opens the zip and checks
        every file against it before reporting success.
      * Keeps the newest -Keep backups and deletes older ones made by
        this script. Nothing else in the destination is touched.

    The vault contents are encrypted with the master password. Keep the
    destination private anyway.

.PARAMETER Profile
    Name of the profile to back up (the folder under ~/.kavach/profiles).
    Required unless -DataDir is given.

.PARAMETER DataDir
    Back up this data directory instead of a profile (for a Kavach started
    with -Dkavach.data.dir). Takes precedence over -Profile.

.PARAMETER Destination
    Folder that receives the zips. Created if missing.
    Default: $HOME\KavachBackups

.PARAMETER Keep
    How many backups to retain. 0 disables pruning. Default: 10.

.EXAMPLE
    .\scripts\backup-kavach.ps1 -Profile Anita

.EXAMPLE
    .\scripts\backup-kavach.ps1 -Profile Anita -Destination D:\Backups\Kavach -Keep 20

.NOTES
    Restore: close that profile, rename its folder (e.g. Anita.old), extract the
    zip into a new ~/.kavach/profiles/<name>, delete MANIFEST.sha256 from it,
    then start Kavach.

    If script execution is blocked, run it with:
      powershell -ExecutionPolicy Bypass -File .\scripts\backup-kavach.ps1
#>
[CmdletBinding()]
param(
    [string]$Profile,
    [string]$DataDir,
    [string]$Destination = (Join-Path $HOME 'KavachBackups'),
    [ValidateRange(0, 1000)]
    [int]$Keep = 10
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Test-FileLocked {
    param([string]$Path)
    # SQLite holds the db open while Kavach runs; an exclusive open fails then.
    try {
        $stream = [System.IO.File]::Open($Path, 'Open', 'ReadWrite', 'None')
        $stream.Close()
        return $false
    } catch [System.IO.IOException] {
        return $true
    }
}

# ---- preconditions -------------------------------------------------------
if (-not $DataDir) {
    if (-not $Profile) {
        throw "Give -Profile <name> (a folder under ~/.kavach/profiles) or -DataDir <path>."
    }
    # The same name rule as the app: no path separators, so nothing outside profiles\ is reachable.
    if ($Profile -notmatch '^[A-Za-z0-9][A-Za-z0-9_-]{0,31}$') {
        throw "Invalid profile name: $Profile"
    }
    $DataDir = Join-Path (Join-Path (Join-Path $HOME '.kavach') 'profiles') $Profile
}
if (-not (Test-Path -LiteralPath $DataDir -PathType Container)) {
    throw "Data directory not found: $DataDir"
}
$DataDir = (Resolve-Path -LiteralPath $DataDir).Path

$db = Join-Path $DataDir 'kavach.db'
if (-not (Test-Path -LiteralPath $db -PathType Leaf)) {
    throw "No kavach.db in $DataDir - is this the right data directory?"
}
if (Test-FileLocked $db) {
    throw "kavach.db is in use. Close Kavach, then run the backup again."
}

# Every file under $Dir as { File; Rel }, Rel being its path below $Dir with '/' separators.
# Built from folder names while walking, not by trimming full paths: a data dir given in 8.3
# short form (C:\Users\ABCDEF~1\...) comes back from Get-ChildItem in long form.
function Get-TreeFiles {
    param([string]$Dir, [string]$Prefix = '')
    foreach ($item in Get-ChildItem -LiteralPath $Dir -Force) {
        if ($item.PSIsContainer) {
            Get-TreeFiles -Dir $item.FullName -Prefix "$Prefix$($item.Name)/"
        } else {
            [pscustomobject]@{ File = $item; Rel = "$Prefix$($item.Name)" }
        }
    }
}

# Recursive: encrypted documents live in documents\ (added in v1.5.0).
$files = @(Get-TreeFiles -Dir $DataDir)
$walFile = $files | Where-Object { $_.Rel -eq 'kavach.db-wal' -and $_.File.Length -gt 0 }
if ($walFile) {
    # Not an error: the WAL holds committed data not yet merged into kavach.db.
    # It is backed up alongside the db and SQLite replays it on next open.
    Write-Host "Note: kavach.db-wal is non-empty; it is included in the backup."
}

if (-not (Test-Path -LiteralPath $Destination)) {
    New-Item -ItemType Directory -Path $Destination | Out-Null
}
$Destination = (Resolve-Path -LiteralPath $Destination).Path
if ($Destination.TrimEnd('\').StartsWith($DataDir.TrimEnd('\'), [StringComparison]::OrdinalIgnoreCase)) {
    throw "Destination must not be inside the data directory."
}

# Entries are added one by one with '/' in their names. Compress-Archive and
# ZipFile.CreateFromDirectory in Windows PowerShell 5.1 (.NET Framework) both write '\' for
# files in subfolders, which unzip tools outside Windows treat as part of the file name.
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

# ---- stage, hash, zip -------------------------------------------------------
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$zipPath = Join-Path $Destination "kavach-backup-$stamp.zip"
$staging = Join-Path ([System.IO.Path]::GetTempPath()) "kavach-backup-$stamp"

New-Item -ItemType Directory -Path $staging | Out-Null
try {
    foreach ($f in $files) {
        $target = Join-Path $staging $f.Rel
        New-Item -ItemType Directory -Path (Split-Path -Parent $target) -Force | Out-Null
        Copy-Item -LiteralPath $f.File.FullName -Destination $target
    }

    $staged = @(Get-TreeFiles -Dir $staging)
    $manifest = foreach ($f in $staged) {
        $h = (Get-FileHash -LiteralPath $f.File.FullName -Algorithm SHA256).Hash
        "$h  $($f.Rel)"
    }
    # ASCII so the manifest reads the same everywhere (file names are ASCII).
    $manifestPath = Join-Path $staging 'MANIFEST.sha256'
    $manifest | Set-Content -LiteralPath $manifestPath -Encoding Ascii

    $zip = [System.IO.Compression.ZipFile]::Open($zipPath, 'Create')
    try {
        foreach ($f in $staged) {
            [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $f.File.FullName, $f.Rel)
        }
        [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $manifestPath, 'MANIFEST.sha256')
    } finally {
        $zip.Dispose()
    }

    # ---- verify: extract and compare every file against the manifest ----
    $verifyDir = "$staging-verify"
    try {
        [System.IO.Compression.ZipFile]::ExtractToDirectory($zipPath, $verifyDir)
        foreach ($line in $manifest) {
            $expected, $name = $line -split '  ', 2
            $extracted = Join-Path $verifyDir ($name.Replace('/', '\'))
            $actual = if (Test-Path -LiteralPath $extracted -PathType Leaf) {
                (Get-FileHash -LiteralPath $extracted -Algorithm SHA256).Hash
            }
            if ($actual -ne $expected) {
                Remove-Item -LiteralPath $zipPath -Force
                throw "Verification failed for $name - backup deleted."
            }
        }
    } finally {
        Remove-Item -LiteralPath $verifyDir -Recurse -Force -ErrorAction SilentlyContinue
    }
} finally {
    Remove-Item -LiteralPath $staging -Recurse -Force -ErrorAction SilentlyContinue
}

$sizeKb = [math]::Round((Get-Item -LiteralPath $zipPath).Length / 1KB, 1)
$docCount = @($files | Where-Object { $_.Rel -like '*.kvdoc' }).Count
Write-Host "Backup OK: $zipPath ($($files.Count) files, $docCount documents, $sizeKb KB, verified)"

# ---- prune old backups ------------------------------------------------------
if ($Keep -gt 0) {
    $old = @(Get-ChildItem -LiteralPath $Destination -File -Filter 'kavach-backup-*.zip' |
        Where-Object { $_.Name -match '^kavach-backup-\d{8}-\d{6}\.zip$' } |
        Sort-Object Name -Descending |
        Select-Object -Skip $Keep)
    foreach ($o in $old) {
        Remove-Item -LiteralPath $o.FullName -Force
        Write-Host "Pruned: $($o.Name)"
    }
}
