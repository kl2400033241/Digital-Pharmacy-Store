<#
.SYNOPSIS
    $env:PGPASSWORD = $Password
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'   # psql writes notices to stderr; judge success by exit code
    try {
        $output = ("SET client_min_messages = warning;" + [Environment]::NewLine + $Sql) |  Zing Zing Pharmacy (Digital Medical & Pharmacy): one-step PostgreSQL setup, seeding and verification.

.DESCRIPTION
  1. Connects to the local PostgreSQL server as the superuser (PGPASSWORD if set, otherwise
     a hidden prompt) and creates, if missing:
       - login role  digital_pharmacy   (application login; owns the database)
       - database    digital_pharmacy   (owned by digital_pharmacy)
       - roles       digital_pharmacy_admin (NOLOGIN, full table/sequence privileges)
                     digital_pharmacy_user  (NOLOGIN, SELECT/INSERT/UPDATE only, no DDL)
  2. Starts the backend against jdbc:postgresql://localhost:5432/digital_pharmacy so Hibernate
     creates the tables and DataSeeder loads the demo data.
  3. Queries the database and writes a report (no secrets) to target/postgres-report.txt.

  Secrets are never written to disk: the superuser password comes from PGPASSWORD or a hidden
  prompt; the digital_pharmacy password comes from DB_PASSWORD or is generated in memory for
  this session (the role password is reset to it on every run). ADMIN_PASSWORD / USER_PASSWORD
  are used for the seeded demo accounts if set, otherwise random values are generated and not shown.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\setup-postgres.ps1
#>
[CmdletBinding()]
param(
    [string]$PsqlPath = 'C:\Program Files\PostgreSQL\17\bin\psql.exe',
    [string]$PgHost = 'localhost',
    [int]$PgPort = 5432,
    [string]$Superuser = 'postgres',
    [int]$BackendPort = 8080,
    [switch]$NoBackend
)

$ErrorActionPreference = 'Stop'
$Database = 'digital_pharmacy'
$AppRole = 'digital_pharmacy'
$BackendDir = Split-Path -Parent $PSScriptRoot
$ReportPath = Join-Path $BackendDir 'target\postgres-report.txt'

function New-RandomSecret([int]$Length = 32) {
    $alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789'
    $bytes = New-Object byte[] $Length
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    -join ($bytes | ForEach-Object { $alphabet[$_ % $alphabet.Length] })
}

function Invoke-Psql([string]$Sql, [string]$Db, [string]$User, [string]$Password) {
    $env:PGPASSWORD = $Password
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'   # psql writes notices to stderr; success is judged by the exit code
    try {
        $output = ("SET client_min_messages = warning;" + [Environment]::NewLine + $Sql) | & $PsqlPath -X -q -v ON_ERROR_STOP=1 -h $PgHost -p $PgPort -U $User -d $Db 2>&1
        if ($LASTEXITCODE -ne 0) { throw "psql failed ($User@$Db): $($output -join [Environment]::NewLine)" }
        return $output
    } finally {
        $ErrorActionPreference = $previous
        Remove-Item Env:PGPASSWORD -ErrorAction SilentlyContinue
    }
}

if (-not (Test-Path $PsqlPath)) { throw "psql not found at '$PsqlPath'. Pass -PsqlPath." }

# ---------- credentials (memory only) ----------
$superPassword = $env:PGPASSWORD
if (-not $superPassword) {
    $secure = Read-Host -AsSecureString "Password for PostgreSQL superuser '$Superuser'"
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try { $superPassword = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
}
$appPassword = if ($env:DB_PASSWORD) { $env:DB_PASSWORD } else { New-RandomSecret 32 }
if ($appPassword -match "'") { throw "DB_PASSWORD must not contain single quotes." }

# ---------- 1. roles and database (as superuser) ----------
Write-Host "Connecting to PostgreSQL at ${PgHost}:$PgPort as '$Superuser'..."
$clusterSql = @"
DO `$`$
BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = '$AppRole') THEN
    CREATE ROLE $AppRole LOGIN PASSWORD '$appPassword';
  ELSE
    ALTER ROLE $AppRole WITH LOGIN PASSWORD '$appPassword';
  END IF;
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'digital_pharmacy_admin') THEN
    CREATE ROLE digital_pharmacy_admin NOLOGIN;
  END IF;
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'digital_pharmacy_user') THEN
    CREATE ROLE digital_pharmacy_user NOLOGIN;
  END IF;
END
`$`$;
SELECT 'CREATE DATABASE $Database OWNER $AppRole ENCODING ''UTF8'''
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = '$Database') \gexec
GRANT digital_pharmacy_admin TO $AppRole;
"@
Invoke-Psql $clusterSql 'postgres' $Superuser $superPassword | Out-Null

$dbSql = @"
ALTER DATABASE $Database OWNER TO $AppRole;
REVOKE ALL ON DATABASE $Database FROM PUBLIC;
GRANT CONNECT, TEMPORARY ON DATABASE $Database TO digital_pharmacy_admin, digital_pharmacy_user;
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO digital_pharmacy_admin;
GRANT USAGE ON SCHEMA public TO digital_pharmacy_user;
-- Existing objects
GRANT ALL PRIVILEGES ON ALL TABLES IN SCHEMA public TO digital_pharmacy_admin;
GRANT ALL PRIVILEGES ON ALL SEQUENCES IN SCHEMA public TO digital_pharmacy_admin;
GRANT SELECT, INSERT, UPDATE ON ALL TABLES IN SCHEMA public TO digital_pharmacy_user;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO digital_pharmacy_user;
-- Objects the application creates later (Hibernate runs as $AppRole)
ALTER DEFAULT PRIVILEGES FOR ROLE $AppRole IN SCHEMA public GRANT ALL PRIVILEGES ON TABLES TO digital_pharmacy_admin;
ALTER DEFAULT PRIVILEGES FOR ROLE $AppRole IN SCHEMA public GRANT ALL PRIVILEGES ON SEQUENCES TO digital_pharmacy_admin;
ALTER DEFAULT PRIVILEGES FOR ROLE $AppRole IN SCHEMA public GRANT SELECT, INSERT, UPDATE ON TABLES TO digital_pharmacy_user;
ALTER DEFAULT PRIVILEGES FOR ROLE $AppRole IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO digital_pharmacy_user;
"@
Invoke-Psql $dbSql $Database $Superuser $superPassword | Out-Null
$superPassword = $null
Write-Host "OK: role '$AppRole', database '$Database', roles 'digital_pharmacy_admin' and 'digital_pharmacy_user' are ready."

# ---------- 2. backend on PostgreSQL ----------
if (-not $NoBackend) {
    $listening = Get-NetTCPConnection -LocalPort $BackendPort -State Listen -ErrorAction SilentlyContinue
    if ($listening) { throw "Port $BackendPort is already in use (pid $($listening[0].OwningProcess)). Stop that process first." }

    $jar = Join-Path $BackendDir 'target\pharmacy-backend-1.0.0.jar'
    if (-not (Test-Path $jar)) {
        Write-Host "Building backend jar..."
        Push-Location $BackendDir
        try { & .\mvnw.cmd -q -B -DskipTests package; if ($LASTEXITCODE -ne 0) { throw "Maven build failed." } }
        finally { Pop-Location }
    }

    # Process-scoped variables: inherited by the backend, never persisted.
    $env:DB_URL = "jdbc:postgresql://${PgHost}:$PgPort/$Database"
    $env:DB_USERNAME = $AppRole
    $env:DB_PASSWORD = $appPassword
    if (-not $env:ADMIN_PASSWORD) { $env:ADMIN_PASSWORD = New-RandomSecret 20 }
    if (-not $env:USER_PASSWORD) { $env:USER_PASSWORD = New-RandomSecret 20 }
    if (-not $env:JWT_SECRET) { $env:JWT_SECRET = New-RandomSecret 64 }
    Remove-Item Env:SPRING_PROFILES_ACTIVE -ErrorAction SilentlyContinue

    $log = Join-Path $BackendDir 'target\backend-postgres.log'
    Write-Host "Starting backend on port $BackendPort against $env:DB_URL ..."
    $proc = Start-Process -FilePath 'java' -ArgumentList @('-jar', "`"$jar`"") -WorkingDirectory $BackendDir `
        -RedirectStandardOutput $log -RedirectStandardError "$log.err" -WindowStyle Hidden -PassThru

    $healthy = $false
    for ($i = 0; $i -lt 90 -and -not $proc.HasExited; $i++) {
        Start-Sleep -Seconds 2
        try {
            $h = Invoke-RestMethod -Uri "http://localhost:$BackendPort/actuator/health" -TimeoutSec 3
            if ($h.status -eq 'UP') { $healthy = $true; break }
        } catch { }
    }
    if (-not $healthy) { throw "Backend did not become healthy. See $log" }
    Write-Host "OK: backend is UP (pid $($proc.Id)). Log: $log"
    Select-String -Path $log -Pattern 'Database engine:' | Select-Object -First 1 | ForEach-Object { Write-Host $_.Line.Trim() }
}

# ---------- 3. verification report (no secrets) ----------
$reportSql = @"
\pset footer off
\echo '== Connection'
SELECT current_database() AS database, current_user AS connected_as, split_part(version(), ',', 1) AS server;
\echo '== Tables in public and exact row counts'
SELECT t.table_name,
       (xpath('/row/c/text()', query_to_xml(format('SELECT count(*) AS c FROM public.%I', t.table_name), false, true, '')))[1]::text::int AS row_count
FROM information_schema.tables t
WHERE t.table_schema = 'public' AND t.table_type = 'BASE TABLE'
ORDER BY t.table_name;
\echo '== PostgreSQL roles'
SELECT r.rolname, r.rolcanlogin AS can_login, r.rolsuper AS superuser, r.rolcreatedb AS create_db,
       coalesce((SELECT string_agg(g.rolname, ', ') FROM pg_auth_members m JOIN pg_roles g ON g.oid = m.roleid
                 WHERE m.member = r.oid), '') AS member_of
FROM pg_roles r WHERE r.rolname LIKE 'digital_pharmacy%' ORDER BY r.rolname;
\echo '== Table privileges per role'
SELECT grantee, string_agg(DISTINCT privilege_type, ', ' ORDER BY privilege_type) AS privileges, count(DISTINCT table_name) AS tables
FROM information_schema.role_table_grants
WHERE table_schema = 'public' AND grantee IN ('digital_pharmacy_admin', 'digital_pharmacy_user')
GROUP BY grantee ORDER BY grantee;
\echo '== Database owner'
SELECT datname, pg_get_userbyid(datdba) AS owner FROM pg_database WHERE datname = current_database();
\echo '== Application accounts (app_users)'
SELECT id, full_name, email, role, enabled, created_at FROM app_users ORDER BY id;
\echo '== Application roles in use'
SELECT role, count(*) AS accounts FROM app_users GROUP BY role ORDER BY role;
\echo '== Sample medicines'
SELECT id, name, strength, category, price, stock_quantity, prescription_required FROM medicines ORDER BY id LIMIT 8;
\echo '== Orders'
SELECT o.id, o.tracking_number, u.email AS customer, o.status, o.payment_method, o.payment_status, o.total_amount, o.placed_at
FROM orders o JOIN app_users u ON u.id = o.user_id ORDER BY o.id;
\echo '== Order status history (tracking milestones)'
SELECT o.tracking_number, h.status, h.location, h.changed_by, h.changed_at
FROM order_status_history h JOIN orders o ON o.id = h.order_id ORDER BY o.id, h.changed_at, h.id LIMIT 20;
"@
$report = Invoke-Psql $reportSql $Database $AppRole $appPassword
New-Item -ItemType Directory -Force -Path (Split-Path $ReportPath) | Out-Null
$report | Out-File -FilePath $ReportPath -Encoding utf8
$report | ForEach-Object { Write-Host $_ }
Write-Host ""
Write-Host "Report saved to $ReportPath (contains no passwords)."
if (-not $NoBackend) {
    Write-Host "The backend keeps running (pid $($proc.Id)) with this session's credentials. Stop it with: Stop-Process -Id $($proc.Id)"
}
