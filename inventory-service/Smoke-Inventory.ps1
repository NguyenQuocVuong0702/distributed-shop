[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
Add-Type -AssemblyName System.Net.Http
$workspacePath=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$config=@{}
foreach($line in Get-Content (Join-Path $workspacePath '.env')) {
    if($line -match '^([A-Z][A-Z0-9_]*)=(.*)$'){$config[$matches[1]]=$matches[2]}
}
if(-not $config['ORDER_TO_INVENTORY_TOKEN']){throw 'Initialize local Inventory credentials first.'}
$port=if($env:INVENTORY_PORT){$env:INVENTORY_PORT}elseif($config['INVENTORY_PORT']){$config['INVENTORY_PORT']}else{'8083'}
if($port -notmatch '^\d+$'){throw 'Invalid Inventory port.'}
$compose=@('compose','--project-name','distributed-shop','--file',(Join-Path $workspacePath 'docker-compose.yml'),'--env-file',(Join-Path $workspacePath '.env'))
$client=[System.Net.Http.HttpClient]::new()
$client.Timeout=[TimeSpan]::FromSeconds(10)
$sku=[Guid]::NewGuid().ToString()
$orders=@([Guid]::NewGuid().ToString(),[Guid]::NewGuid().ToString(),[Guid]::NewGuid().ToString())
$prefix='smoke-'+[Guid]::NewGuid().ToString()
$orderSql=($orders | ForEach-Object {"'$_'"}) -join ','
$seedWhere="product_id LIKE '22222222-2222-4222-8222-22222222222%'"
function Sql([string]$sql) {
    $bash='export MYSQL_PWD=$INVENTORY_DB_PASSWORD; tr -d ''\r'' | mysql --protocol=TCP --host=127.0.0.1 --user=inventory_user --database=inventory_db --batch --skip-column-names --raw'
    $output=$sql | & docker @compose exec -T mysql bash -o pipefail -c $bash
    if($LASTEXITCODE -ne 0){throw 'Inventory fixture SQL failed; credentials withheld.'}
    return $output
}
function Request([string]$method,[string]$path,[string]$body,[string]$key,[int]$expected,[bool]$auth=$true) {
    $message=[System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::new($method),'http://127.0.0.1:'+$port+'/internal/v1/inventory'+$path)
    if($auth){$message.Headers.Authorization=[System.Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer',$config['ORDER_TO_INVENTORY_TOKEN'])}
    $null=$message.Headers.TryAddWithoutValidation('X-Correlation-ID',[Guid]::NewGuid().ToString())
    if($key){$null=$message.Headers.TryAddWithoutValidation('Idempotency-Key',$key)}
    if($body){$message.Content=[System.Net.Http.StringContent]::new($body,[Text.Encoding]::UTF8,'application/json')}
    try {
        $reply=$client.SendAsync($message).GetAwaiter().GetResult()
        try {
            $text=$reply.Content.ReadAsStringAsync().GetAwaiter().GetResult()
            if([int]$reply.StatusCode -ne $expected){throw "Unexpected Inventory status: $method $path -> $([int]$reply.StatusCode)"}
            Write-Host "$method $path -> $expected $text"
            return [PSCustomObject]@{Body=$text;Json=(ConvertFrom-Json -InputObject $text)}
        }finally{$reply.Dispose()}
    }finally{$message.Dispose()}
}
$fixture=$false
$before=@(Sql "SELECT CONCAT_WS('|',product_id,on_hand_quantity,reserved_quantity,version) FROM inventory_stock WHERE $seedWhere ORDER BY product_id;")
if($before.Count -ne 5){throw 'Expected five demo stock rows; stopped before fixture creation.'}
try {
    $null=Sql "INSERT INTO inventory_stock(product_id,on_hand_quantity,reserved_quantity,version) VALUES ('$sku',10,0,1);"
    $fixture=$true
    $items='[{"productId":"'+$sku+'","quantity":2}]'
    $body='{"orderId":"'+$orders[0]+'","items":'+$items+'}'
    $null=Request 'POST' '/availability' ('{"items":'+$items+'}') '' 200
    $reserved=Request 'POST' '/reservations' $body ($prefix+'-reserve') 201
    $id=$reserved.Json.data.reservationId
    $replay=Request 'POST' '/reservations' $body ($prefix+'-reserve') 201
    if($reserved.Body -cne $replay.Body){throw 'Idempotency replay changed.'}
    $null=Request 'GET' ('/reservations/'+$id) '' '' 200
    $null=Request 'GET' ('/reservations/by-order/'+$orders[0]) '' '' 200
    $null=Request 'POST' ('/reservations/'+$id+'/confirm') ('{"orderId":"'+$orders[0]+'"}') ($prefix+'-confirm') 200
    $null=Request 'POST' ('/reservations/'+$id+'/returns') ('{"orderId":"'+$orders[0]+'","reason":"ORDER_COMPENSATION"}') ($prefix+'-return') 200
    $secondBody='{"orderId":"'+$orders[1]+'","items":'+$items+'}'
    $null=Request 'POST' '/reservations' $secondBody ($prefix+'-reserve2') 201
    $null=Request 'POST' ('/reservations/by-order/'+$orders[1]+'/release') '{"reason":"ORDER_COMPENSATION"}' ($prefix+'-release2') 200
    $null=Request 'POST' ('/reservations/by-order/'+$orders[2]+'/release') '{"reason":"ORDER_COMPENSATION"}' ($prefix+'-tombstone') 200
    $null=Request 'POST' '/reservations' ('{"orderId":"'+$orders[2]+'","items":'+$items+'}') ($prefix+'-late-reserve') 409
    $null=Request 'POST' '/availability' ('{"items":'+$items+'}') '' 401 $false
    $state=@(Sql "SELECT CONCAT_WS('|',on_hand_quantity,reserved_quantity) FROM inventory_stock WHERE product_id='$sku';")
    if($state.Count -ne 1 -or $state[0] -cne '10|0'){throw 'Temporary stock did not return to its initial state.'}
}finally {
    if($fixture){
        $null=Sql @"
START TRANSACTION;
SELECT order_id FROM inventory_orders WHERE order_id IN ($orderSql) ORDER BY order_id FOR UPDATE;
SELECT product_id FROM inventory_stock WHERE product_id='$sku' FOR UPDATE;
DELETE FROM idempotency_records WHERE caller_principal='service:order' AND idempotency_key LIKE '$prefix%';
DELETE ri FROM reservation_items ri JOIN reservations r ON ri.reservation_id=r.reservation_id WHERE r.order_id IN ($orderSql);
DELETE FROM reservations WHERE order_id IN ($orderSql);
DELETE FROM inventory_orders WHERE order_id IN ($orderSql);
DELETE FROM inventory_stock WHERE product_id='$sku';
COMMIT;
"@
    }
    $client.Dispose()
    $config=$null
}
$after=@(Sql "SELECT CONCAT_WS('|',product_id,on_hand_quantity,reserved_quantity,version) FROM inventory_stock WHERE $seedWhere ORDER BY product_id;")
if(($before -join "`n") -cne ($after -join "`n")){throw 'Demo seed changed; investigate before further testing.'}
Write-Output 'PASS: real container APIs and replay verified; temporary SKU/orders removed; five demo stock rows and versions unchanged.'
