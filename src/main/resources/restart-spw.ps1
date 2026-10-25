param(
    [Parameter(Mandatory=$true)][int]$HostProcessId,
    [Parameter(Mandatory=$true)][long]$HostStartMillis,
    [Parameter(Mandatory=$true)][string]$HostExecutable,
    [Parameter(Mandatory=$true)][string]$SteamExecutable,
    [Parameter(Mandatory=$true)][string]$ReadyFile,
    [Parameter(Mandatory=$true)][string]$ReadyToken
)
$ErrorActionPreference = 'Stop'
$readyPath = [IO.Path]::GetFullPath($ReadyFile)
if ([IO.Path]::GetDirectoryName($readyPath) -ne $PSScriptRoot -or
    [IO.Path]::GetFileName($readyPath) -notmatch '^restart-ready-[0-9a-f-]{36}\.tmp$') {
    throw 'Unexpected restart marker path'
}
try {
    if (-not [IO.File]::Exists($SteamExecutable)) { throw 'Steam executable is missing' }
    $hostProcess = [Diagnostics.Process]::GetProcessById($HostProcessId)
    $started = ([DateTimeOffset]$hostProcess.StartTime.ToUniversalTime()).ToUnixTimeMilliseconds()
    if ([Math]::Abs($started - $HostStartMillis) -gt 2000 -or
        [IO.Path]::GetFullPath($hostProcess.MainModule.FileName) -ne [IO.Path]::GetFullPath($HostExecutable)) {
        throw 'The original player process has changed'
    }
    [IO.File]::WriteAllText($readyPath, $ReadyToken, (New-Object Text.UTF8Encoding($false)))
    if (-not $hostProcess.WaitForExit(30000)) { throw 'The player did not exit; relaunch cancelled' }
    Start-Sleep -Milliseconds 500
    Start-Process -FilePath $SteamExecutable -ArgumentList @('-applaunch', '3009140') -WindowStyle Hidden
} catch {
    [IO.File]::WriteAllText((Join-Path $PSScriptRoot 'restart-error.log'), $_.Exception.Message)
    exit 1
} finally {
    if ([IO.File]::Exists($readyPath)) { [IO.File]::Delete($readyPath) }
}
