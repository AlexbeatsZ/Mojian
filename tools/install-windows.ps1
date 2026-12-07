param(
    [Parameter(Mandatory = $true)][string]$SourceExecutable,
    [string]$PreviousExecutable
)
$ErrorActionPreference = 'Stop'
$source = Get-Item -LiteralPath $SourceExecutable
if ($source.VersionInfo.ProductName -ne 'Mojian') { throw 'Source is not a Mojian release.' }
$running = Get-CimInstance Win32_Process -Filter "Name='Mojian.exe' OR Name='Notein-win.exe' OR Name='dotnet.exe'" |
    Where-Object { $_.Name -ne 'dotnet.exe' -or $_.CommandLine -match '(?i)Mojian\.dll' }
if ($running) { throw 'Close Mojian normally before updating; no process was stopped.' }

$directory = Join-Path $env:LOCALAPPDATA 'Programs\Mojian'
$target = Join-Path $directory 'Mojian.exe'
New-Item -ItemType Directory -Force -Path $directory | Out-Null
if ($source.FullName -ne $target) {
    $staging = Join-Path $directory 'Mojian.exe.installing'
    try {
        Copy-Item -LiteralPath $source.FullName -Destination $staging -Force
        Move-Item -LiteralPath $staging -Destination $target -Force
    } finally {
        if (Test-Path -LiteralPath $staging) { Remove-Item -LiteralPath $staging -Force }
    }
}

# Install in the current user's Start Menu Programs, without a desktop shortcut.
$programs = [Environment]::GetFolderPath('Programs')
$name = [string][char]0x58A8 + [char]0x7B3A + ' Mojian'
$shortcutPath = Join-Path $programs ($name + '.lnk')
$shell = New-Object -ComObject WScript.Shell
$shortcut = $shell.CreateShortcut($shortcutPath)
$shortcut.TargetPath = $target
$shortcut.WorkingDirectory = $directory
$shortcut.IconLocation = $target + ',0'
$shortcut.Description = 'Mojian handwriting and notes'
$shortcut.Save()
$verified = $shell.CreateShortcut($shortcutPath)
if ($verified.TargetPath -ne $target -or !(Test-Path -LiteralPath $verified.TargetPath)) {
    throw 'Start Menu shortcut verification failed.'
}

# An obsolete build executable is removed only when explicitly supplied by the caller.
if ($PreviousExecutable -and (Test-Path -LiteralPath $PreviousExecutable)) {
    $previous = Get-Item -LiteralPath $PreviousExecutable
    if ($previous.FullName -ne $target) {
        if ($previous.Name -ne 'Mojian.exe' -or $previous.VersionInfo.ProductName -ne 'Mojian') {
            throw 'Refusing to remove an unrelated executable.'
        }
        Remove-Item -LiteralPath $previous.FullName -Force
    }
}
[pscustomobject]@{
    Executable = $target
    Version = (Get-Item -LiteralPath $target).VersionInfo.ProductVersion
    Shortcut = $shortcutPath
    ShortcutTarget = $verified.TargetPath
} | ConvertTo-Json -Compress
