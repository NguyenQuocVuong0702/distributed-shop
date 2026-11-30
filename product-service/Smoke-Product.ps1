[CmdletBinding()]
param([switch]$Restart)
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[System.Text.UTF8Encoding]::new($false)
Add-Type -AssemblyName System.Net.Http
$workspacePath=[System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$config=@{}
foreach($line in Get-Content -LiteralPath (Join-Path $workspacePath '.env')) {
    if($line -match '^([A-Z][A-Z0-9_]*)=(.*)$'){$config[$matches[1]]=$matches[2]}
}
foreach($key in @('DEMO_CUSTOMER_A_TOKEN','ORDER_TO_PRODUCT_TOKEN')) {
    if(-not $config[$key]){throw 'Initialize local Product demo credentials first.'}
}
$port=if($env:PRODUCT_PORT){$env:PRODUCT_PORT}elseif($config['PRODUCT_PORT']){$config['PRODUCT_PORT']}else{'8082'}
if($port -notmatch '^\d+$'){throw 'Invalid local Product port.'}
$baseUri='http://127.0.0.1:'+$port
$client=[System.Net.Http.HttpClient]::new()
$client.Timeout=[TimeSpan]::FromSeconds(5)
$compose=@('compose','--project-name','distributed-shop','--file',(Join-Path $workspacePath 'docker-compose.yml'),'--env-file',(Join-Path $workspacePath '.env'))
function Request([string]$Method,[string]$Path,[string]$Token,[string]$Body,[int]$Expected) {
    $message=[System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::new($Method),$baseUri+$Path)
    if($Token){$message.Headers.Authorization=[System.Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer',$Token)}
    $null=$message.Headers.TryAddWithoutValidation('X-Correlation-ID',[Guid]::NewGuid().ToString())
    if($Body){$message.Content=[System.Net.Http.StringContent]::new($Body,[Text.Encoding]::UTF8,'application/json')}
    try {
        $reply=$client.SendAsync($message).GetAwaiter().GetResult()
        try{
            $text=$reply.Content.ReadAsStringAsync().GetAwaiter().GetResult()
            if([int]$reply.StatusCode -ne $Expected){throw "Unexpected status for $Method $Path : $([int]$reply.StatusCode)"}
            Write-Output "$Method $Path -> $Expected"
            Write-Output $text
        }finally{$reply.Dispose()}
        return [PSCustomObject]@{Body=$text;Data=(ConvertFrom-Json -InputObject $text)}
    }finally{$message.Dispose()}
}
try {
    $list=@(Request 'GET' '/api/v1/products' $config['DEMO_CUSTOMER_A_TOKEN'] '' 200)
    $list | Where-Object {$_ -is [string]} | Write-Output
    $listResult=$list | Where-Object {$_ -isnot [string]} | Select-Object -Last 1
    if($listResult.Data.data.Count -ne 5){throw 'Expected exactly five demo products.'}
    Request 'GET' '/api/v1/products/22222222-2222-4222-8222-222222222222' $config['DEMO_CUSTOMER_A_TOKEN'] '' 200 | Where-Object {$_ -is [string]} | Write-Output
    $body='{"items":[{"productId":"22222222-2222-4222-8222-222222222222","quantity":2},{"productId":"22222222-2222-4222-8222-222222222223","quantity":3}]}'
    Request 'POST' '/internal/v1/products/price-quotes' $config['ORDER_TO_PRODUCT_TOKEN'] $body 200 | Where-Object {$_ -is [string]} | Write-Output
    Request 'GET' '/api/v1/products' '' '' 401 | Where-Object {$_ -is [string]} | Write-Output
    Request 'GET' '/api/v1/products' 'invalid-local-token' '' 401 | Where-Object {$_ -is [string]} | Write-Output
    Request 'POST' '/internal/v1/products/price-quotes' $config['DEMO_CUSTOMER_A_TOKEN'] $body 403 | Where-Object {$_ -is [string]} | Write-Output
    Request 'GET' '/api/v1/products/not-a-uuid' $config['DEMO_CUSTOMER_A_TOKEN'] '' 400 | Where-Object {$_ -is [string]} | Write-Output
    if($Restart) {
        $mysqlBefore=& docker @compose ps -q mysql
        & docker @compose restart product-service
        if($LASTEXITCODE -ne 0){throw 'Product restart failed.'}
        $deadline=[DateTime]::UtcNow.AddSeconds(180)
        $ready=$false
        do {
            try {
                $health=$client.GetAsync($baseUri+'/actuator/health/readiness').GetAwaiter().GetResult()
                try{$ready=$health.IsSuccessStatusCode}finally{$health.Dispose()}
            }catch{$ready=$false}
            if(-not $ready){Start-Sleep -Seconds 2}
        }while(-not $ready -and [DateTime]::UtcNow -lt $deadline)
        if(-not $ready){throw 'Product readiness timeout.'}
        $after=@(Request 'GET' '/api/v1/products' $config['DEMO_CUSTOMER_A_TOKEN'] '' 200)
        $after | Where-Object {$_ -is [string]} | Write-Output
        $afterResult=$after | Where-Object {$_ -isnot [string]} | Select-Object -Last 1
        if($afterResult.Body -cne $listResult.Body){throw 'Product seed changed after restart.'}
        $mysqlAfter=& docker @compose ps -q mysql
        if($mysqlBefore -cne $mysqlAfter){throw 'MySQL container unexpectedly changed.'}
        Write-Output 'PASS: Product restart preserved exact ordered demo data; MySQL container unchanged.'
    }
}finally{$client.Dispose();$config=$null}
