<#
.SYNOPSIS
  Runs the parallel MPI batch jobs against the digital_pharmacy database.
.EXAMPLE
  .\run-mpi.ps1 -Ranks 4 -Job all
.NOTES
  Reads DB_HOST, DB_PORT, DB_NAME, DB_USERNAME and DB_PASSWORD (or DB_URL) from
  the environment. When DB_PASSWORD is not set it asks for it in a hidden prompt
  and keeps it only in this process. Nothing is written to disk.
#>
param(
    [ValidateRange(1, 32)][int]$Ranks = 4,
    [ValidateSet('inventory', 'analytics', 'reconcile', 'all')][string]$Job = 'all',
    [switch]$Pretty
)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

$python = Join-Path $PSScriptRoot '.venv\Scripts\python.exe'
if (-not (Test-Path $python)) { throw 'Run .\setup.ps1 first.' }
$mpiexec = if ($env:MPI_EXEC) { $env:MPI_EXEC } else { Join-Path $PSScriptRoot '.venv\Library\bin\mpiexec.exe' }
if (-not (Test-Path $mpiexec)) { $mpiexec = (Get-Command mpiexec -ErrorAction Stop).Source }
$env:PATH = "$(Split-Path $mpiexec);$env:PATH"

$cleanup = $false
if (-not $env:DB_PASSWORD) {
    $secure = Read-Host -AsSecureString "Password for PostgreSQL role '$(if ($env:DB_USERNAME) { $env:DB_USERNAME } else { 'digital_pharmacy' })'"
    $env:DB_PASSWORD = [System.Net.NetworkCredential]::new('', $secure).Password
    $cleanup = $true
}
try {
    $json = & $mpiexec -n $Ranks $python -u pharmacy_mpi.py --job $Job
    $code = $LASTEXITCODE
    if ($Pretty) { $json | ConvertFrom-Json | ConvertTo-Json -Depth 12 } else { $json }
    exit $code
} finally {
    if ($cleanup) { Remove-Item Env:DB_PASSWORD -ErrorAction SilentlyContinue }
}
