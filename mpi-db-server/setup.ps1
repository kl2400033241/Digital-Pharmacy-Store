# Creates mpi-db-server/.venv with mpi4py, psycopg and an MPI runtime, then runs
# a three-rank smoke test (no database access).
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

$python = 'python'
if (Get-Command py -ErrorAction SilentlyContinue) { $python = 'py' }
if (-not (Test-Path .venv)) {
    & $python -m venv .venv
}
& .\.venv\Scripts\python.exe -m pip install --quiet --upgrade pip
& .\.venv\Scripts\python.exe -m pip install --quiet -r requirements.txt

$mpiexec = Join-Path $PSScriptRoot '.venv\Library\bin\mpiexec.exe'
if (-not (Test-Path $mpiexec)) { $mpiexec = (Get-Command mpiexec -ErrorAction Stop).Source }
$env:PATH = "$(Split-Path $mpiexec);$env:PATH"
& $mpiexec -n 3 .\.venv\Scripts\python.exe -c "from mpi4py import MPI; c = MPI.COMM_WORLD; print(f'rank {c.Get_rank()} of {c.Get_size()} ready')"
Write-Host "MPI runtime: $mpiexec"
