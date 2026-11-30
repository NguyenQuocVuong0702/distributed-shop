[CmdletBinding()]
param([switch]$RestartPayment)
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
Add-Type -AssemblyName System.Net.Http
$workspacePath=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$config=@{}
foreach($line in Get-Content (Join-Path $workspacePath '.env')){if($line -match '^([A-Z][A-Z0-9_]*)=(.*)$'){$config[$matches[1]]=$matches[2]}}
foreach($key in @('DEMO_CUSTOMER_A_TOKEN','ORDER_TO_PAYMENT_TOKEN','PAYMENT_TO_ORDER_TOKEN')){if(-not $config[$key]){throw 'Initialize local demo credentials first; values withheld.'}}
$urls=@{}
foreach($service in @('order','payment')){$key=$service.ToUpperInvariant()+'_PORT';$port=if($config[$key]){$config[$key]}elseif($service -eq 'order'){'8081'}else{'8084'};if($port -notmatch '^\d+$'){throw 'Invalid service port.'};$urls[$service]='http://127.0.0.1:'+$port}
$compose=@('compose','--project-name','distributed-shop','--file',(Join-Path $workspacePath 'docker-compose.yml'),'--env-file',(Join-Path $workspacePath '.env'))
$client=[System.Net.Http.HttpClient]::new();$client.Timeout=[TimeSpan]::FromSeconds(10)
$prefix='baseline-'+[Guid]::NewGuid().ToString()
$cases=@()
foreach($name in @('approve','decline','expire','cancel')){$cases+=[PSCustomObject]@{Name=$name;Sku=[Guid]::NewGuid().ToString();OrderId=$null;Correlation=[Guid]::NewGuid().ToString();Scenario=if($name -eq 'approve'){'APPROVE'}elseif($name -eq 'decline'){'DECLINE'}else{'DELAYED_APPROVE'};CreateKey=$prefix+'-'+$name}}
$seedIds=@('22222222-2222-4222-8222-222222222222','22222222-2222-4222-8222-222222222223','22222222-2222-4222-8222-222222222224','22222222-2222-4222-8222-222222222225','22222222-2222-4222-8222-222222222226')
if(@($cases | Where-Object {$_.Sku -in $seedIds}).Count){throw 'Fixture UUID collided with seed; stopped.'}
$seedSql=($seedIds | ForEach-Object {"'$_'"}) -join ','
function InvokeCompose([string[]]$arguments){$previous=$ErrorActionPreference;try{$ErrorActionPreference='Continue';& docker @compose @arguments;$code=$LASTEXITCODE}finally{$ErrorActionPreference=$previous};if($code -ne 0){throw 'A scoped Docker operation failed.'}}
function Sql([string]$service,[string]$sql){
 if($service -notin @('order','payment','product','inventory')){throw 'Unknown database owner.'}
 $secretName=$service.ToUpperInvariant()+'_DB_PASSWORD'
 $bash='export MYSQL_PWD=$'+$secretName+'; tr -d ''\r'' | mysql --protocol=TCP --host=127.0.0.1 --user='+$service+'_user --database='+$service+'_db --batch --skip-column-names --raw'
 $result=$sql | & docker @compose exec -T mysql bash -o pipefail -c $bash
 if($LASTEXITCODE -ne 0){throw 'Scoped fixture SQL failed; credentials withheld.'}
 return $result
}
function Api([string]$service,[string]$method,[string]$path,[string]$token,[string]$body,[string]$key,[string]$correlation,[int]$status,[bool]$quiet=$false){
 $request=[Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::new($method),$urls[$service]+$path)
 $request.Headers.Authorization=[Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer',$token)
 $null=$request.Headers.TryAddWithoutValidation('X-Correlation-ID',$correlation)
 if($key){$null=$request.Headers.TryAddWithoutValidation('Idempotency-Key',$key)}
 if($body){$request.Content=[Net.Http.StringContent]::new($body,[Text.Encoding]::UTF8,'application/json')}
 try{$reply=$client.SendAsync($request).GetAwaiter().GetResult();try{
  $text=$reply.Content.ReadAsStringAsync().GetAwaiter().GetResult()
  if([int]$reply.StatusCode -ne $status){throw "Unexpected HTTP status: $service $method $path -> $([int]$reply.StatusCode)"}
  if(-not $quiet){Write-Host "$service $method $path -> $status"}
  return [PSCustomObject]@{Body=$text;Json=(ConvertFrom-Json -InputObject $text)}
 }finally{$reply.Dispose()}}finally{$request.Dispose()}
}
function GetOrder($case){return (Api 'order' 'GET' ('/api/v1/orders/'+$case.OrderId) $config['DEMO_CUSTOMER_A_TOKEN'] '' '' $case.Correlation 200 $true).Json.data}
function GetPayment($case){return (Api 'payment' 'GET' ('/internal/v1/payments/by-order/'+$case.OrderId) $config['ORDER_TO_PAYMENT_TOKEN'] '' '' $case.Correlation 200 $true).Json.data}
function CreateOrder($case){
 $body='{"items":[{"productId":"'+$case.Sku+'","quantity":2}],"simulationScenario":"'+$case.Scenario+'"}'
 $reply=Api 'order' 'POST' '/api/v1/orders' $config['DEMO_CUSTOMER_A_TOKEN'] $body $case.CreateKey $case.Correlation 202
 $case.OrderId=$reply.Json.data.orderId
 if($reply.Json.data.totalAmount -ne 500000){throw 'Server quote did not match fixture price.'}
 return $reply
}
function WaitOrder($case,[string]$expected){
 $deadline=[DateTime]::UtcNow.AddSeconds(120)
 do{$order=GetOrder $case;if($order.status -eq $expected){return $order};if($order.status -eq 'MANUAL_REVIEW'){throw ('Order requires investigation: '+$case.OrderId)};Start-Sleep -Seconds 1}while([DateTime]::UtcNow -lt $deadline)
 throw ('Order did not reach '+$expected+': '+$case.OrderId)
}
function WaitUnknown($case){
 $deadline=[DateTime]::UtcNow.AddSeconds(20)
 do{$order=GetOrder $case;if($order.paymentId){$payment=GetPayment $case;if($payment.status -eq 'UNKNOWN'){return $payment}};Start-Sleep -Milliseconds 250}while([DateTime]::UtcNow -lt $deadline)
 throw ('No started delayed payment observed: '+$case.OrderId)
}
function Stock($case,[int]$onHand){$row=@(Sql 'inventory' "SELECT CONCAT_WS('|',on_hand_quantity,reserved_quantity) FROM inventory_stock WHERE product_id='$($case.Sku)';");if($row.Count -ne 1 -or $row[0] -cne ($onHand.ToString()+'|0')){throw ('Incorrect fixture stock: '+$case.Name)}}
function Ledger($case,[int]$debit,[int]$refund){$rows=@(Sql 'payment' "SELECT CONCAT_WS('|',SUM(operation='DEBIT'),SUM(operation='REFUND')) FROM payment_ledger l JOIN payments p ON p.payment_id=l.payment_id WHERE p.order_id='$($case.OrderId)';");$expected=$debit.ToString()+'|'+$refund.ToString();if($rows.Count -ne 1 -or $rows[0] -cne $expected){if($debit -eq 0 -and $refund -eq 0){$count=Sql 'payment' "SELECT COUNT(*) FROM payment_ledger l JOIN payments p ON p.payment_id=l.payment_id WHERE p.order_id='$($case.OrderId)';";if($count -eq '0'){return}};throw ('Incorrect fixture ledger: '+$case.Name)}}
$productBefore=@(Sql 'product' "SELECT CONCAT_WS('|',product_id,name,COALESCE(description,'<null>'),unit_price,currency,status,price_version,updated_at) FROM products WHERE product_id IN ($seedSql) ORDER BY product_id;")
$inventoryBefore=@(Sql 'inventory' "SELECT CONCAT_WS('|',product_id,on_hand_quantity,reserved_quantity,version) FROM inventory_stock WHERE product_id IN ($seedSql) ORDER BY product_id;")
if($productBefore.Count -ne 5 -or $inventoryBefore.Count -ne 5){throw 'Five demo seeds required before verification.'}
$completed=$false
try{
 foreach($case in $cases){$null=Sql 'product' "INSERT INTO products(product_id,name,unit_price,currency,status,price_version,updated_at) VALUES ('$($case.Sku)','Baseline REST verification fixture',250000,'VND','ACTIVE',1,UTC_TIMESTAMP(3));";$null=Sql 'inventory' "INSERT INTO inventory_stock(product_id,on_hand_quantity,reserved_quantity,version) VALUES ('$($case.Sku)',10,0,1);"}
 $accepted=CreateOrder $cases[0];$null=WaitOrder $cases[0] 'CONFIRMED';$payment=GetPayment $cases[0]
 if($payment.status -ne 'SUCCEEDED' -or $payment.amount -ne 500000){throw 'APPROVE did not succeed.'};Stock $cases[0] 8;Ledger $cases[0] 1 0
 $byId=Api 'payment' 'GET' ('/internal/v1/payments/'+$payment.paymentId) $config['ORDER_TO_PAYMENT_TOKEN'] '' '' $cases[0].Correlation 200
 if($byId.Json.data.orderId -cne $cases[0].OrderId){throw 'Payment detail did not match order.'}
 $null=Api 'payment' 'GET' '/internal/v1/payments' $config['ORDER_TO_PAYMENT_TOKEN'] '' '' $cases[0].Correlation 403
 $replay=CreateOrder $cases[0];if($replay.Body -cne $accepted.Body){throw 'Order create replay changed.'}
 $event=@(Sql 'payment' "SELECT event_id FROM payment_notifications WHERE order_id='$($cases[0].OrderId)' AND event_type='PaymentSucceeded';")[0]
 $payload=@(Sql 'payment' "SELECT payload_json FROM payment_notifications WHERE event_id='$event';")[0]
 $null=Api 'order' 'POST' ('/internal/v1/orders/'+$cases[0].OrderId+'/payment-results') $config['PAYMENT_TO_ORDER_TOKEN'] $payload ('payment-result-'+$event) $cases[0].Correlation 202
 Ledger $cases[0] 1 0
 Write-Host "APPROVE: Order=$($cases[0].OrderId) CONFIRMED; Payment=SUCCEEDED 500000 VND; stock 10 -> 8; debit=1."
 $null=CreateOrder $cases[1];$null=WaitOrder $cases[1] 'CANCELLED';$decline=GetPayment $cases[1]
 if($decline.status -ne 'FAILED' -or -not $decline.closureRequested){throw 'DECLINE not safely closed.'};Stock $cases[1] 10;Ledger $cases[1] 0 0
 Write-Host "DECLINE: Order=$($cases[1].OrderId) CANCELLED; Payment=FAILED; stock=10; debit=0."
 $null=CreateOrder $cases[2];$null=WaitUnknown $cases[2];$null=CreateOrder $cases[3];$null=WaitUnknown $cases[3]
 $lateIds="'$($cases[2].OrderId)','$($cases[3].OrderId)'"
 $beforeRestart=@(Sql 'payment' "SELECT CONCAT_WS('|',p.payment_id,w.started_at,w.resolve_at) FROM payments p JOIN payment_work w ON w.payment_id=p.payment_id WHERE p.order_id IN ($lateIds) ORDER BY p.order_id;")
 $null=Sql 'inventory' "UPDATE reservations r JOIN reservation_items i ON i.reservation_id=r.reservation_id SET r.expires_at=UTC_TIMESTAMP(3) WHERE r.order_id='$($cases[2].OrderId)' AND i.product_id='$($cases[2].Sku)';"
 $null=Api 'order' 'POST' ('/api/v1/orders/'+$cases[3].OrderId+'/cancellations') $config['DEMO_CUSTOMER_A_TOKEN'] '{"reason":"CUSTOMER_REQUESTED"}' ($prefix+'-cancel-request') $cases[3].Correlation 202
 if($RestartPayment){InvokeCompose @('stop','payment-service');Start-Sleep -Seconds 2;InvokeCompose @('up','-d','--no-deps','--wait','--wait-timeout','180','payment-service')}
 $afterRestart=@(Sql 'payment' "SELECT CONCAT_WS('|',p.payment_id,w.started_at,w.resolve_at) FROM payments p JOIN payment_work w ON w.payment_id=p.payment_id WHERE p.order_id IN ($lateIds) ORDER BY p.order_id;")
 if(($beforeRestart -join "`n") -cne ($afterRestart -join "`n")){throw 'Payment restart reset ID/start/deadline.'}
 foreach($case in @($cases[2],$cases[3])){$null=WaitOrder $case 'CANCELLED';$p=GetPayment $case;if($p.status -ne 'REFUNDED' -or -not $p.closureRequested){throw 'Late payment was not refunded safely.'};Stock $case 10;Ledger $case 1 1;Write-Host "LATE $($case.Name): Order=$($case.OrderId) CANCELLED; Payment=REFUNDED; stock=10; debit=1/refund=1."}
 $orderIds=($cases | ForEach-Object {"'$($_.OrderId)'"}) -join ','
 $deadline=[DateTime]::UtcNow.AddSeconds(45)
 do{$pending=Sql 'payment' "SELECT COUNT(*) FROM payment_notifications WHERE order_id IN ($orderIds) AND delivered_at IS NULL;";if($pending -eq '0'){break};Start-Sleep -Seconds 1}while([DateTime]::UtcNow -lt $deadline)
 if($pending -ne '0'){throw 'Callback delivery unresolved; fixture retained for investigation.'}
 $completed=$true
}finally{
 if($completed){
  Write-Host 'All fixture orders/financial outcomes/callbacks are settled; stopping only this project services for scoped fixture cleanup.'
  InvokeCompose @('stop','order-service','payment-service','inventory-service','product-service')
  try{
   $orderIds=($cases | ForEach-Object {"'$($_.OrderId)'"}) -join ',';$skus=($cases | ForEach-Object {"'$($_.Sku)'"}) -join ','
   foreach($case in $cases){
    $null=Sql 'order' "DELETE FROM api_idempotency WHERE route IN ('/api/v1/orders/$($case.OrderId)/cancellations','/internal/v1/orders/$($case.OrderId)/payment-results') OR (caller_principal='customer:demo-a' AND idempotency_key LIKE '$prefix%');"
    $null=Sql 'payment' "DELETE FROM api_idempotency WHERE idempotency_key LIKE 'order-$($case.OrderId)-%' OR idempotency_key LIKE '$prefix%';"
    $null=Sql 'inventory' "DELETE FROM idempotency_records WHERE idempotency_key LIKE 'order-$($case.OrderId)-%';"
   }
   $null=Sql 'order' "START TRANSACTION; DELETE FROM payment_inbox WHERE order_id IN ($orderIds); DELETE FROM order_actions WHERE order_id IN ($orderIds); DELETE FROM order_progress WHERE order_id IN ($orderIds); DELETE FROM order_items WHERE order_id IN ($orderIds); DELETE FROM orders WHERE order_id IN ($orderIds); COMMIT;"
   $null=Sql 'payment' "START TRANSACTION; DELETE FROM payment_notifications WHERE order_id IN ($orderIds); DELETE l FROM payment_ledger l JOIN payments p ON p.payment_id=l.payment_id WHERE p.order_id IN ($orderIds); DELETE w FROM payment_work w JOIN payments p ON p.payment_id=w.payment_id WHERE p.order_id IN ($orderIds); DELETE FROM payments WHERE order_id IN ($orderIds); DELETE FROM payment_orders WHERE order_id IN ($orderIds); COMMIT;"
   $null=Sql 'inventory' "START TRANSACTION; DELETE i FROM reservation_items i JOIN reservations r ON r.reservation_id=i.reservation_id WHERE r.order_id IN ($orderIds); DELETE FROM reservations WHERE order_id IN ($orderIds); DELETE FROM inventory_orders WHERE order_id IN ($orderIds); DELETE FROM inventory_stock WHERE product_id IN ($skus); COMMIT;"
   $null=Sql 'product' "DELETE FROM products WHERE product_id IN ($skus);"
  }finally{InvokeCompose @('up','-d','--wait','--wait-timeout','180','product-service','inventory-service','payment-service','order-service')}
 }else{Write-Host 'Verification incomplete; fixture records retained, no seed reset performed.'}
 $client.Dispose();$config=$null
}
$productAfter=@(Sql 'product' "SELECT CONCAT_WS('|',product_id,name,COALESCE(description,'<null>'),unit_price,currency,status,price_version,updated_at) FROM products WHERE product_id IN ($seedSql) ORDER BY product_id;")
$inventoryAfter=@(Sql 'inventory' "SELECT CONCAT_WS('|',product_id,on_hand_quantity,reserved_quantity,version) FROM inventory_stock WHERE product_id IN ($seedSql) ORDER BY product_id;")
if(($productBefore -join "`n") -cne ($productAfter -join "`n") -or ($inventoryBefore -join "`n") -cne ($inventoryAfter -join "`n")){throw 'Seed comparison failed; investigate without overwriting data.'}
Write-Output 'PASS: four real container baseline flows, callback replay, late expiry/cancellation and Payment restart; fixture removed, seed unchanged, all services restarted.'
