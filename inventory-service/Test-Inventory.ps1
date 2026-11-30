[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
$workspacePath=[System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
if(-not $env:JAVA_HOME){$env:JAVA_HOME=Split-Path (Split-Path (Get-Command java).Source)}
$env:MAVEN_USER_HOME=Join-Path $workspacePath '.m2'
$env:MAVEN_OPTS='-Xmx512m -XX:+UseSerialGC'
if(-not $env:DOCKER_HOST){
    $endpoint=& docker context inspect --format '{{json .Endpoints.docker.Host}}'
    if($LASTEXITCODE -ne 0){throw 'Docker context unavailable.'}
    $env:DOCKER_HOST=ConvertFrom-Json -InputObject ($endpoint -join "`n")
}
& (Join-Path $PSScriptRoot 'mvnw.cmd') -f (Join-Path $PSScriptRoot 'pom.xml') ('-Dmaven.repo.local='+ (Join-Path $workspacePath '.m2/repository')) -B verify
if($LASTEXITCODE -ne 0){throw 'Inventory build/tests failed. See inventory-service/target/surefire-reports.'}
