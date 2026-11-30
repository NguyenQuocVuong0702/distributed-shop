[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
$workspacePath=[System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$envPath=Join-Path $workspacePath '.env'
if(-not (Test-Path -LiteralPath $envPath -PathType Leaf)){throw 'Initialize MySQL .env first.'}
$stream=[System.IO.File]::Open($envPath,[System.IO.FileMode]::Open,[System.IO.FileAccess]::ReadWrite,[System.IO.FileShare]::None)
$rng=[System.Security.Cryptography.RandomNumberGenerator]::Create()
$sha=[System.Security.Cryptography.SHA256]::Create()
try {
    $reader=[System.IO.StreamReader]::new($stream,[System.Text.UTF8Encoding]::new($false),$true,1024,$true)
    try{$existing=$reader.ReadToEnd()}finally{$reader.Dispose()}
    $values=@{}
    foreach($line in ($existing -split "`r?`n")) {
        if($line -match '^([A-Z][A-Z0-9_]*)=(.*)$') {
            if($values.ContainsKey($matches[1])){throw 'Duplicate .env key; resolve configuration without printing secrets.'}
            $values[$matches[1]]=$matches[2]
        }
    }
    $append=@()
    foreach($tokenKey in @('DEMO_CUSTOMER_A_TOKEN','DEMO_CUSTOMER_B_TOKEN','ORDER_TO_PRODUCT_TOKEN')) {
        $digestKey=$tokenKey+'_SHA256'
        if(-not $values.ContainsKey($tokenKey)) {
            if($values.ContainsKey($digestKey)){throw 'A digest already exists without its local demo token; refusing to replace it.'}
            $randomBytes=New-Object byte[] 32
            $rng.GetBytes($randomBytes)
            $values[$tokenKey]=[BitConverter]::ToString($randomBytes).Replace('-','').ToLowerInvariant()
            $append+=$tokenKey+'='+$values[$tokenKey]
        }
        if($values[$tokenKey] -notmatch '^[A-Za-z0-9_-]{32,128}$'){throw 'Invalid local demo token; left unchanged.'}
        $digest=[BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($values[$tokenKey]))).Replace('-','').ToLowerInvariant()
        if($values.ContainsKey($digestKey)) {
            if($values[$digestKey] -cne $digest){throw 'Existing token/digest mismatch; refusing to overwrite.'}
        } else { $append+=$digestKey+'='+$digest }
    }
    if($append.Count) {
        $payload="`n# Local demo auth for Product; keep all values private.`n"+($append -join "`n")+"`n"
        $bytes=[System.Text.UTF8Encoding]::new($false).GetBytes($payload)
        $stream.Position=$stream.Length
        $stream.Write($bytes,0,$bytes.Length)
        $stream.Flush()
        Write-Output 'Appended missing Product demo credentials; existing .env bytes preserved. Values hidden.'
    }else{Write-Output 'Product demo config already exists and matches; .env unchanged.'}
}finally{$stream.Dispose();$rng.Dispose();$sha.Dispose();$values=$null;$append=$null;$payload=$null}
