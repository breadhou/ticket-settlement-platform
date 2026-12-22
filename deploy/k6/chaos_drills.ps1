<#
.SYNOPSIS
    Automated chaos drill script for the ticket-settlement-platform.

.DESCRIPTION
    Safely exercises the three core financial resilience drills (compatible with Windows PowerShell 5.1 & 7+):
      1. DuplicateCallback : Fires 10 concurrent duplicate payment callbacks to verify idempotency.
      2. LatePayConflict   : Injects a delayed payment callback after order timeout close to trigger auto-refund.
      3. ReconcileSelfHeal : Injects a simulated dropped callback (channel bill exists, local PAY_INIT) and triggers reconciliation.

.EXAMPLE
    .\deploy\k6\chaos_drills.ps1 -Drill All -OrderNo ORD202612180001 -PayNo PAY202612180001 -AmountFen 38000 -DryRun
    .\deploy\k6\chaos_drills.ps1 -Drill DuplicateCallback -PayNo PAY202612180001 -OrderNo ORD202612180001 -AmountFen 38000
    .\deploy\k6\chaos_drills.ps1 -Drill LatePayConflict -PayNo PAY202612180002 -OrderNo ORD202612180002 -DelaySeconds 910
    .\deploy\k6\chaos_drills.ps1 -Drill ReconcileSelfHeal -BillDate 2026-12-18
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $false)]
    [ValidateSet('All', 'DuplicateCallback', 'LatePayConflict', 'ReconcileSelfHeal')]
    [string]$Drill = 'All',

    [Parameter(Mandatory = $false)]
    [string]$BaseUrl = 'http://127.0.0.1:8080',

    [Parameter(Mandatory = $false)]
    [string]$OrderNo = 'ORD_DEMO_1001',

    [Parameter(Mandatory = $false)]
    [string]$PayNo = 'PAY_DEMO_1001',

    [Parameter(Mandatory = $false)]
    [int64]$AmountFen = 38000,

    [Parameter(Mandatory = $false)]
    [int]$RepeatCount = 10,

    [Parameter(Mandatory = $false)]
    [int]$DelaySeconds = 910,

    [Parameter(Mandatory = $false)]
    [string]$BillDate = (Get-Date -Format 'yyyy-MM-dd'),

    [Parameter(Mandatory = $false)]
    [string]$JwtToken = '',

    [Parameter(Mandatory = $false)]
    [int]$TimeoutSec = 10,

    [Parameter(Mandatory = $false)]
    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function New-RequestHeaders {
    $headers = @{
        'Content-Type' = 'application/json'
        'X-Trace-Id'   = ('chaos' + [Guid]::NewGuid().ToString('N'))
    }
    if (-not [string]::IsNullOrWhiteSpace($JwtToken)) {
        $headers['Authorization'] = "Bearer $JwtToken"
    }
    return $headers
}

function Invoke-ApiJson {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Method,
        [Parameter(Mandatory = $true)]
        [string]$Path,
        [Parameter(Mandatory = $false)]
        [hashtable]$Body = $null
    )

    $uri = $BaseUrl.TrimEnd('/') + $Path
    $headers = New-RequestHeaders
    $jsonBody = $null
    if ($null -ne $Body) {
        $jsonBody = $Body | ConvertTo-Json -Depth 6 -Compress
    }

    if ($DryRun) {
        Write-Host "[DRY-RUN] $Method $uri" -ForegroundColor Cyan
        if ($null -ne $jsonBody) {
            Write-Host "          Body: $jsonBody" -ForegroundColor DarkGray
        }
        return [pscustomobject]@{ dryRun = $true; uri = $uri; body = $jsonBody }
    }

    $params = @{
        Uri             = $uri
        Method          = $Method
        Headers         = $headers
        TimeoutSec      = $TimeoutSec
        ErrorAction     = 'Stop'
    }
    if ($null -ne $jsonBody) {
        $params['Body'] = [System.Text.Encoding]::UTF8.GetBytes($jsonBody)
    }

    try {
        return Invoke-RestMethod @params
    }
    catch {
        $msg = $_.Exception.Message
        Write-Warning "Request failed: $Method $uri -> $msg"
        return [pscustomobject]@{ failed = $true; uri = $uri; error = $msg }
    }
}

function Start-DuplicateCallbackDrill {
    Write-Host ''
    Write-Host '=== Drill 1: Concurrent Duplicate Payment Callback Storm ===' -ForegroundColor Yellow
    Write-Host "OrderNo=$OrderNo  PayNo=$PayNo  AmountFen=$AmountFen  RepeatCount=$RepeatCount"

    if ($DryRun) {
        $null = Invoke-ApiJson -Method 'POST' -Path '/api/v1/mock-channel/pay' -Body @{
            payNo          = $PayNo
            orderNo        = $OrderNo
            amountFen      = $AmountFen
            repeatCount    = $RepeatCount
            delaySeconds   = 0
            channelTradeNo = "CH_DUP_$PayNo"
        }
        Write-Host "[DRY-RUN] Would also fire $RepeatCount parallel jobs hitting /api/v1/mock-channel/pay." -ForegroundColor Cyan
        return
    }

    # Step 1: Notify mock channel endpoint to emit duplicate callbacks
    $mockResp = Invoke-ApiJson -Method 'POST' -Path '/api/v1/mock-channel/pay' -Body @{
        payNo          = $PayNo
        orderNo        = $OrderNo
        amountFen      = $AmountFen
        repeatCount    = $RepeatCount
        delaySeconds   = 0
        channelTradeNo = "CH_DUP_$PayNo"
    }
    Write-Host ('Mock-channel response: ' + ($mockResp | ConvertTo-Json -Depth 4 -Compress))

    # Step 2: Additionally burst N parallel background jobs directly against mock-channel pay
    $jobs = @()
    $targetUri = $BaseUrl.TrimEnd('/') + '/api/v1/mock-channel/pay'
    $sharedPayload = @{
        payNo          = $PayNo
        orderNo        = $OrderNo
        amountFen      = $AmountFen
        repeatCount    = 1
        delaySeconds   = 0
        channelTradeNo = "CH_DUP_$PayNo"
    } | ConvertTo-Json -Depth 4 -Compress

    $authHeader = $JwtToken
    for ($i = 1; $i -le $RepeatCount; $i++) {
        $jobs += Start-Job -ScriptBlock {
            param($uri, $payload, $jwt, $reqTimeout, $seq)
            $hdr = @{
                'Content-Type' = 'application/json'
                'X-Trace-Id'   = ("chaosdup$seq" + [Guid]::NewGuid().ToString('N'))
            }
            if (-not [string]::IsNullOrWhiteSpace($jwt)) {
                $hdr['Authorization'] = "Bearer $jwt"
            }
            try {
                $resp = Invoke-RestMethod -Uri $uri -Method Post -Headers $hdr -Body ([System.Text.Encoding]::UTF8.GetBytes($payload)) -TimeoutSec $reqTimeout -ErrorAction Stop
                return [pscustomobject]@{ seq = $seq; ok = $true; resp = ($resp | ConvertTo-Json -Depth 3 -Compress) }
            }
            catch {
                return [pscustomobject]@{ seq = $seq; ok = $false; resp = $_.Exception.Message }
            }
        } -ArgumentList $targetUri, $sharedPayload, $authHeader, $TimeoutSec, $i
    }

    $results = $jobs | Wait-Job | Receive-Job
    $jobs | Remove-Job -Force

    $okCount = @($results | Where-Object { $_.ok }).Count
    $failCount = $results.Count - $okCount
    Write-Host "Concurrent burst completed: ok=$okCount, failed=$failCount" -ForegroundColor Green
    Write-Host 'Verify in DB: t_ledger_entry MUST have exactly 1 DEBIT + 1 CREDIT pair for this pay_no.' -ForegroundColor DarkGray
}

function Start-LatePayConflictDrill {
    Write-Host ''
    Write-Host '=== Drill 2: Delayed Payment Callback After Timeout Close (Auto-Refund) ===' -ForegroundColor Yellow
    Write-Host "OrderNo=$OrderNo  PayNo=$PayNo  AmountFen=$AmountFen  DelaySeconds=$DelaySeconds"

    $resp = Invoke-ApiJson -Method 'POST' -Path '/api/v1/mock-channel/pay' -Body @{
        payNo          = $PayNo
        orderNo        = $OrderNo
        amountFen      = $AmountFen
        delaySeconds   = $DelaySeconds
        repeatCount    = 1
        channelTradeNo = "CH_LATE_$PayNo"
    }
    Write-Host ('Delayed pay injection response: ' + ($resp | ConvertTo-Json -Depth 4 -Compress)) -ForegroundColor Green
    Write-Host 'Verify after delay: t_order status MUST move CLOSED(50)->REFUND_PENDING(60)->REFUNDED(70), stock untouched, t_refund_order created.' -ForegroundColor DarkGray
}

function Start-ReconcileSelfHealDrill {
    Write-Host ''
    Write-Host '=== Drill 3: Dropped Callback Channel Bill & Offline Reconcile Self-Heal ===' -ForegroundColor Yellow
    Write-Host "BillDate=$BillDate  OrderNo=$OrderNo  PayNo=$PayNo  AmountFen=$AmountFen"

    # Step 1: Ask mock channel to record a real channel bill while dropping the callback
    $dropResp = Invoke-ApiJson -Method 'POST' -Path '/api/v1/mock-channel/pay' -Body @{
        payNo          = $PayNo
        orderNo        = $OrderNo
        amountFen      = $AmountFen
        delaySeconds   = 0
        repeatCount    = 1
        dropCallback   = $true
        channelTradeNo = "CH_DROP_$PayNo"
    }
    Write-Host ('Drop-callback injection response: ' + ($dropResp | ConvertTo-Json -Depth 4 -Compress))

    # Step 2: Trigger manual reconciliation for the target bill date
    $recResp = Invoke-ApiJson -Method 'POST' -Path "/api/v1/admin/reconcile/trigger?billDate=$BillDate" -Body @{
        billDate = $BillDate
    }
    Write-Host ('Reconcile trigger response: ' + ($recResp | ConvertTo-Json -Depth 5 -Compress)) -ForegroundColor Green
    Write-Host 'Verify in DB: t_reconcile_batch updated and t_reconcile_diff marks CHANNEL_MORE as handle_status=1 (auto-fixed).' -ForegroundColor DarkGray
}

Write-Host "Starting Ticket Platform Chaos Drills | BaseUrl=$BaseUrl | Drill=$Drill | DryRun=$($DryRun.IsPresent)" -ForegroundColor Cyan

switch ($Drill) {
    'DuplicateCallback' { Start-DuplicateCallbackDrill }
    'LatePayConflict'   { Start-LatePayConflictDrill }
    'ReconcileSelfHeal' { Start-ReconcileSelfHealDrill }
    'All' {
        Start-DuplicateCallbackDrill
        Start-LatePayConflictDrill
        Start-ReconcileSelfHealDrill
    }
}

Write-Host ''
Write-Host 'Chaos drill run finished.' -ForegroundColor Cyan
