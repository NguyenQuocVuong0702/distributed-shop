[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
$workspacePath=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
if(-not $env:JAVA_HOME){$env:JAVA_HOME=Split-Path (Split-Path (Get-Command java).Source)}
$env:MAVEN_USER_HOME=Join-Path $workspacePath '.m2'
$env:MAVEN_OPTS='-Xmx512m -XX:+UseSerialGC'
$env:TEST_WORKSPACE=$workspacePath
$config=@{}
foreach($line in Get-Content (Join-Path $workspacePath '.env')){if($line -match '^([A-Z][A-Z0-9_]*)=(.*)$'){$config[$matches[1]]=$matches[2]}}
foreach($key in @('ORDER_TO_PRODUCT_TOKEN','ORDER_TO_INVENTORY_TOKEN','PRODUCT_DB_PASSWORD','INVENTORY_DB_PASSWORD')){
 if(-not $config[$key]){throw 'Existing Product/Inventory configuration is required; values withheld.'}
 [Environment]::SetEnvironmentVariable('TEST_'+$key,$config[$key],'Process')
}
$env:TEST_MYSQL_PORT=if($config['MYSQL_PORT']){$config['MYSQL_PORT']}else{'3306'}
$env:TEST_PRODUCT_URL='http://127.0.0.1:'+$(if($config['PRODUCT_PORT']){$config['PRODUCT_PORT']}else{'8082'})
$env:TEST_INVENTORY_URL='http://127.0.0.1:'+$(if($config['INVENTORY_PORT']){$config['INVENTORY_PORT']}else{'8083'})
if(-not $env:DOCKER_HOST){$endpoint=& docker context inspect --format '{{json .Endpoints.docker.Host}}';if($LASTEXITCODE -ne 0){throw 'Docker context unavailable.'};$env:DOCKER_HOST=ConvertFrom-Json -InputObject ($endpoint -join "`n")}
try{
 & (Join-Path $workspacePath 'order-service/mvnw.cmd') -f (Join-Path $workspacePath 'order-service/pom.xml') ('-Dmaven.repo.local='+(Join-Path $workspacePath '.m2/repository')) -B '-Dmaven.test.skip=true' package
 if($LASTEXITCODE -ne 0){throw 'Build of actual Order application failed.'}
 & (Join-Path $PSScriptRoot 'mvnw.cmd') -f (Join-Path $PSScriptRoot 'pom.xml') ('-Dmaven.repo.local='+(Join-Path $workspacePath '.m2/repository')) -B verify
 if($LASTEXITCODE -ne 0){throw 'Payment tests failed. See payment-service/target/surefire-reports.'}
}finally{
 foreach($key in @('ORDER_TO_PRODUCT_TOKEN','ORDER_TO_INVENTORY_TOKEN','PRODUCT_DB_PASSWORD','INVENTORY_DB_PASSWORD')){[Environment]::SetEnvironmentVariable('TEST_'+$key,$null,'Process')}
 $config=$null
}
