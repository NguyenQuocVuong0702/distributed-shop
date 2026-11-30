[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$workspacePath = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$envPath = Join-Path $workspacePath '.env'

if (Test-Path -LiteralPath $envPath) {
    Write-Output '.env already exists; left unchanged.'
    return
}

$randomGenerator = [System.Security.Cryptography.RandomNumberGenerator]::Create()
try {
    $lines = @(
        '# Local development credentials. Never commit or print this file.'
        'MYSQL_PORT=3306'
        'MYSQL_CPUS=1.0'
        'MYSQL_MEMORY_LIMIT=1g'
    )
    foreach ($variable in @('MYSQL_ROOT_PASSWORD', 'ORDER_DB_PASSWORD', 'PRODUCT_DB_PASSWORD', 'INVENTORY_DB_PASSWORD', 'PAYMENT_DB_PASSWORD')) {
        $randomBytes = New-Object byte[] 32
        $randomGenerator.GetBytes($randomBytes)
        $credential = [BitConverter]::ToString($randomBytes).Replace('-', '').ToLowerInvariant()
        $lines += $variable + '=' + $credential
    }
    $content = ($lines -join "`n") + "`n"
    $stream = [System.IO.File]::Open($envPath, [System.IO.FileMode]::CreateNew, [System.IO.FileAccess]::Write, [System.IO.FileShare]::None)
    try {
        $bytes = [System.Text.UTF8Encoding]::new($false).GetBytes($content)
        $stream.Write($bytes, 0, $bytes.Length)
    } finally {
        $stream.Dispose()
    }
    Write-Output 'Created ignored local .env with independent random credentials; values not displayed.'
} finally {
    $randomGenerator.Dispose()
    $credential = $null
    $content = $null
    $lines = $null
}
