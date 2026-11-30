[CmdletBinding()]
param([switch]$Restart)

$ErrorActionPreference = 'Stop'
$workspacePath = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$composeArgs = @('compose', '--project-name', 'distributed-shop', '--file', (Join-Path $workspacePath 'docker-compose.yml'), '--env-file', (Join-Path $workspacePath '.env'))
$probe = '__infra_probe_' + [Guid]::NewGuid().ToString('N')
$script = [System.IO.File]::ReadAllText((Join-Path $PSScriptRoot 'verify.sh')).Replace("`r`n", "`n")

function Invoke-Probe([string]$Mode) {
    # Windows PowerShell appends CRLF to native stdin even when file contents use LF.
    $command = "tr -d '\r' | bash -s -- $Mode $probe"
    $script | & docker @composeArgs exec -T mysql bash -o pipefail -c $command
    if ($LASTEXITCODE -ne 0) { throw "MySQL verification failed in $Mode mode. Probe: $probe" }
}

function Wait-MySqlHealthy {
    $containerIds = @(& docker @composeArgs ps -q mysql)
    if ($LASTEXITCODE -ne 0 -or $containerIds.Count -ne 1) { throw 'Expected one MySQL container in distributed-shop.' }
    $containerId = $containerIds[0].Trim()
    $deadline = [DateTime]::UtcNow.AddSeconds(180)
    do {
        $health = & docker inspect --format '{{.State.Health.Status}}' $containerId
        if ($LASTEXITCODE -ne 0) { throw 'Could not inspect MySQL health.' }
        if ($health -eq 'healthy') { return }
        Start-Sleep -Seconds 2
    } while ([DateTime]::UtcNow -lt $deadline)
    throw 'MySQL did not become healthy within 180 seconds.'
}

& docker @composeArgs config --quiet
if ($LASTEXITCODE -ne 0) { throw 'Invalid Docker Compose configuration.' }
Wait-MySqlHealthy
try {
    Invoke-Probe 'pre'
    if ($Restart) {
        & docker @composeArgs restart mysql
        if ($LASTEXITCODE -ne 0) { throw 'MySQL restart failed.' }
        Wait-MySqlHealthy
        Invoke-Probe 'post'
    } else {
        Write-Output 'Restart persistence check skipped; use -Restart to run it explicitly.'
    }
} finally {
    Invoke-Probe 'cleanup'
}
& docker @composeArgs ps
& docker stats --no-stream --format '{{.Name}} | CPU {{.CPUPerc}} | RAM {{.MemUsage}} | {{.MemPerc}}' (& docker @composeArgs ps -q mysql)
if ($LASTEXITCODE -ne 0) { throw 'Could not read Docker stats.' }
