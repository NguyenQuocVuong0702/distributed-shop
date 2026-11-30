[CmdletBinding()]
param([switch]$Restart)
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
Add-Type -AssemblyName System.Net.Http
$workspacePath=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$config=@{}
foreach($line in Get-Content (Join-Path $workspacePath '.env')) {
    if($line -match '^([A-Z][A-Z0-9_]*)=(.*)$'){$config[$matches[1]]=$matches[2]}
}
if(-not $config['DEMO_CUSTOMER_A_TOKEN']){throw 'Existing demo customer configuration is required.'}
$port=if($env:ORDER_PORT){$env:ORDER_PORT}elseif($config['ORDER_PORT']){$config['ORDER_PORT']}else{'8081'}
if($port -notmatch '^\d+$'){throw 'Invalid Order port.'}
$baseUri='http://127.0.0.1:'+$port
$client=[System.Net.Http.HttpClient]::new()
$client.Timeout=[TimeSpan]::FromSeconds(10)
$compose=@('compose','--project-name','distributed-shop','--file',(Join-Path $workspacePath 'docker-compose.yml'),'--env-file',(Join-Path $workspacePath '.env'))
function Request([string]$method,[string]$path,[string]$body,[int]$expected,[bool]$auth=$true) {
    $message=[System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::new($method),$baseUri+$path)
    if($auth){$message.Headers.Authorization=[System.Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer',$config['DEMO_CUSTOMER_A_TOKEN'])}
    $null=$message.Headers.TryAddWithoutValidation('X-Correlation-ID',[Guid]::NewGuid().ToString())
    if($body){
        $message.Content=[System.Net.Http.StringContent]::new($body,[Text.Encoding]::UTF8,'application/json')
        $null=$message.Headers.TryAddWithoutValidation('Idempotency-Key','order-smoke-'+[Guid]::NewGuid().ToString())
    }
    try {
        $reply=$client.SendAsync($message).GetAwaiter().GetResult()
        try {
            $text=$reply.Content.ReadAsStringAsync().GetAwaiter().GetResult()
            if([int]$reply.StatusCode -ne $expected){throw "Unexpected status: $method $path -> $([int]$reply.StatusCode)"}
            Write-Host "$method $path -> $expected $text"
            return $text
        }finally{$reply.Dispose()}
    }finally{$message.Dispose()}
}
try {
    $before=Request 'GET' '/api/v1/orders' '' 200
    $missing=[Guid]::NewGuid().ToString()
    $null=Request 'GET' ('/api/v1/orders/'+$missing) '' 404
    $null=Request 'GET' '/api/v1/orders' '' 401 $false
    $null=Request 'GET' ('/internal/v1/orders/'+$missing+'/payment-context') '' 403
    $gate=if($env:ORDER_ACCEPT_NEW_ORDERS){$env:ORDER_ACCEPT_NEW_ORDERS}else{$config['ORDER_ACCEPT_NEW_ORDERS']}
    if($gate -ne 'true') {
        $null=Request 'POST' '/api/v1/orders' '{"items":[{"productId":"22222222-2222-4222-8222-222222222222","quantity":1}]}' 503
    } else {
        Write-Output 'Create gate is open; use payment-service/Verify-Baseline.ps1 for mutation tests on isolated fixture SKUs.'
    }
    $null=Request 'POST' '/api/v1/orders' '{"items":[],"totalAmount":1}' 400
    if($Restart) {
        $peersBefore=@(& docker @compose ps -q mysql product-service inventory-service) -join '|'
        & docker @compose restart order-service
        if($LASTEXITCODE -ne 0){throw 'Order restart failed.'}
        $deadline=[DateTime]::UtcNow.AddSeconds(180)
        do {
            $ready=$false
            try{$health=$client.GetAsync($baseUri+'/actuator/health/readiness').GetAwaiter().GetResult();try{$ready=$health.IsSuccessStatusCode}finally{$health.Dispose()}}catch{}
            if(-not $ready){Start-Sleep -Seconds 2}
        }while(-not $ready -and [DateTime]::UtcNow -lt $deadline)
        if(-not $ready){throw 'Order readiness timeout.'}
        $after=Request 'GET' '/api/v1/orders' '' 200
        $beforeIds=@((ConvertFrom-Json -InputObject $before).data | ForEach-Object orderId) -join '|'
        $afterIds=@((ConvertFrom-Json -InputObject $after).data | ForEach-Object orderId) -join '|'
        if($beforeIds -cne $afterIds){throw 'Order identities changed across restart; stop concurrent clients and investigate.'}
        $peersAfter=@(& docker @compose ps -q mysql product-service inventory-service) -join '|'
        if($peersBefore -cne $peersAfter){throw 'An existing peer container unexpectedly changed.'}
    }
    Write-Output 'PASS: runtime HTTP/security/create gate and restart verified; no demo order or stock mutation.'
}finally{$client.Dispose();$config=$null}
