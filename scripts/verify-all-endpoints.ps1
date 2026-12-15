param(
    [string]$BaseUrl = "http://localhost:8080"
)

$ErrorActionPreference = "Stop"
$passed = 0
$failed = 0

function Invoke-Api {
    param(
        [string]$Method,
        [string]$Path,
        [hashtable]$Headers = @{},
        [string]$Body = $null
    )
    $uri = "$BaseUrl$Path"
    $params = @{
        Method          = $Method
        Uri             = $uri
        Headers         = $Headers
        UseBasicParsing = $true
    }
    if (-not [string]::IsNullOrEmpty($Body)) {
        $params.ContentType = "application/json"
        $params.Body = $Body
    }
    try {
        $resp = Invoke-WebRequest @params
        return [pscustomobject]@{ Status = [int]$resp.StatusCode; Body = $resp.Content }
    } catch [System.Net.WebException] {
        $webResp = $_.Exception.Response
        if ($null -eq $webResp) { throw }
        $stream = $webResp.GetResponseStream()
        $reader = New-Object System.IO.StreamReader($stream)
        $raw = $reader.ReadToEnd()
        return [pscustomobject]@{ Status = [int]$webResp.StatusCode; Body = $raw }
    }
}

function Assert-Test {
    param(
        [string]$Name,
        [scriptblock]$Block
    )
    try {
        & $Block
        $script:passed++
        Write-Host "[PASS] $Name" -ForegroundColor Green
    } catch {
        $script:failed++
        Write-Host "[FAIL] $Name -> $($_.Exception.Message)" -ForegroundColor Red
    }
}

function Assert-Eq($Expected, $Actual, [string]$Msg = "") {
    if ($Expected -ne $Actual) {
        throw "$Msg Expected '$Expected', got '$Actual'"
    }
}

function Assert-True([bool]$Cond, [string]$Msg = "Assertion failed") {
    if (-not $Cond) { throw $Msg }
}

$runId = [guid]::NewGuid().ToString().Substring(0, 8)
Write-Host "=== ktor-sec Full Endpoint & Scenario Verification ($BaseUrl) [runId=$runId] ===" -ForegroundColor Cyan

# 1. Health, Docs, Console, Metrics
Assert-Test "GET /health/live, /health/ready, /health -> 200 OK" {
    foreach ($p in @("/health/live", "/health/ready", "/health")) {
        $r = Invoke-Api "GET" $p
        Assert-Eq 200 $r.Status $p
    }
}

Assert-Test "GET /openapi.yaml, /docs, /admin, /metrics -> 200 OK" {
    $spec = Invoke-Api "GET" "/openapi.yaml"
    Assert-Eq 200 $spec.Status
    $docs = Invoke-Api "GET" "/docs"
    Assert-Eq 200 $docs.Status
    $admin = Invoke-Api "GET" "/admin"
    Assert-Eq 200 $admin.Status
    Assert-True ($admin.Body -match "ktor-sec Admin Console") "Missing Admin Console title"
    Assert-True ($admin.Body -match "Feature Flags") "Missing Feature Flags tab"
    $metrics = Invoke-Api "GET" "/metrics"
    Assert-Eq 200 $metrics.Status
}

# 2. Workflows & Mermaid DAG
Assert-Test "GET /v1/workflows & /v1/admin/workflows/pix-cashout/mermaid" {
    $wfs = Invoke-Api "GET" "/v1/workflows"
    Assert-Eq 200 $wfs.Status
    $arr = $wfs.Body | ConvertFrom-Json
    Assert-True ($arr.Count -ge 2) "Expected >= 2 workflows"

    $mmd = Invoke-Api "GET" "/v1/admin/workflows/pix-cashout/mermaid"
    Assert-Eq 200 $mmd.Status
    Assert-True ($mmd.Body -match "VALIDATE_ACCOUNT") "Expected VALIDATE_ACCOUNT in Mermaid"

    $missing = Invoke-Api "GET" "/v1/admin/workflows/non-existent-wf/mermaid"
    Assert-Eq 404 $missing.Status
}

# 3. Tenants Registry & Isolation
$tenantA = "qa-a-$runId"
$tenantB = "qa-b-$runId"

Assert-Test "Tenants CRUD, validation boundaries (400/409/404), and lifecycle (SUSPENDED -> 403)" {
    $list = Invoke-Api "GET" "/v1/admin/tenants"
    Assert-Eq 200 $list.Status

    $badSlug = Invoke-Api "POST" "/v1/admin/tenants" -Body '{"id":"Invalid Tenant!","name":"Bad"}'
    Assert-Eq 400 $badSlug.Status

    $tooLong = ("a" * 65)
    $overflow = Invoke-Api "POST" "/v1/admin/tenants" -Body "{`"id`":`"$tooLong`",`"name`":`"TooLong`"}"
    Assert-Eq 400 $overflow.Status

    $cA = Invoke-Api "POST" "/v1/admin/tenants" -Body "{`"id`":`"$tenantA`",`"name`":`"QA Tenant A`"}"
    Assert-Eq 201 $cA.Status

    $dup = Invoke-Api "POST" "/v1/admin/tenants" -Body "{`"id`":`"$tenantA`",`"name`":`"Dup`"}"
    Assert-Eq 409 $dup.Status

    $cB = Invoke-Api "POST" "/v1/admin/tenants" -Body "{`"id`":`"$tenantB`",`"name`":`"QA Tenant B`"}"
    Assert-Eq 201 $cB.Status

    $getA = Invoke-Api "GET" "/v1/admin/tenants/$tenantA"
    Assert-Eq 200 $getA.Status

    $protDefault = Invoke-Api "PATCH" "/v1/admin/tenants/default/status" -Body '{"status":"SUSPENDED"}'
    Assert-Eq 400 $protDefault.Status

    $suspB = Invoke-Api "PATCH" "/v1/admin/tenants/$tenantB/status" -Body '{"status":"SUSPENDED"}'
    Assert-Eq 200 $suspB.Status

    $blocked = Invoke-Api "POST" "/v1/workflows/pix-cashout/executions" -Headers @{
        "Idempotency-Key" = [guid]::NewGuid().ToString()
        "X-Tenant-Id"     = $tenantB
    } -Body '{"amount":50}'
    Assert-Eq 403 $blocked.Status

    $actB = Invoke-Api "PATCH" "/v1/admin/tenants/$tenantB/status" -Body '{"status":"ACTIVE"}'
    Assert-Eq 200 $actB.Status

    $ghost = Invoke-Api "POST" "/v1/workflows/pix-cashout/executions" -Headers @{
        "Idempotency-Key" = [guid]::NewGuid().ToString()
        "X-Tenant-Id"     = "ghost-$runId"
    } -Body '{"amount":50}'
    Assert-Eq 404 $ghost.Status
}

# 4. Feature Flags 2.0 (Deterministic Bucketing, A/B/n Variants, CEL Rules) & Canary Rollouts
$flagKey = "qa_ab_$runId"
Assert-Test "Feature Flags 2.0 CRUD, A/B/n evaluation, CEL rule override, and Canary Rollouts" {
    $putFlag = Invoke-Api "PUT" "/v1/admin/flags/$flagKey" -Body @"
{
  "tenant_id": "$tenantA",
  "enabled": true,
  "value": "default_v",
  "description": "QA A/B/n flag",
  "rollout_percentage": 100,
  "salt": "qa-salt-$runId",
  "stickiness_key": "payload.account_id",
  "variants": [
    {"name": "control", "value": "v1", "weight": 50},
    {"name": "challenger", "value": "v2", "weight": 50}
  ],
  "rules": [
    {"condition": "payload.tier == 'VIP'", "value": "vip_override"}
  ]
}
"@
    Assert-Eq 200 $putFlag.Status

    $eval1 = Invoke-Api "POST" "/v1/admin/flags/$flagKey/evaluate" -Body "{`"tenant_id`":`"$tenantA`",`"correlation_id`":`"c1`",`"payload`":{`"account_id`":`"acc-1`"}}"
    $eval2 = Invoke-Api "POST" "/v1/admin/flags/$flagKey/evaluate" -Body "{`"tenant_id`":`"$tenantA`",`"correlation_id`":`"c2`",`"payload`":{`"account_id`":`"acc-1`"}}"
    Assert-Eq 200 $eval1.Status
    $j1 = $eval1.Body | ConvertFrom-Json
    $j2 = $eval2.Body | ConvertFrom-Json
    Assert-Eq $j1.bucket $j2.bucket "Same stickinessKey must yield identical bucket"
    Assert-Eq $j1.variant $j2.variant "Same stickinessKey must yield identical variant"

    $evalVip = Invoke-Api "POST" "/v1/admin/flags/$flagKey/evaluate" -Body "{`"tenant_id`":`"$tenantA`",`"correlation_id`":`"c3`",`"payload`":{`"tier`":`"VIP`"}}"
    $jv = $evalVip.Body | ConvertFrom-Json
    Assert-Eq "RULE_MATCH" $jv.reason
    Assert-Eq "vip_override" $jv.value

    $putRollout = Invoke-Api "PUT" "/v1/admin/rollouts/pix-cashout" -Body "{`"tenant_id`":`"$tenantA`",`"target_version`":`"1.0.0`",`"percentage`":100,`"enabled`":true}"
    Assert-Eq 200 $putRollout.Status

    $badRollout = Invoke-Api "PUT" "/v1/admin/rollouts/pix-cashout" -Body "{`"tenant_id`":`"$tenantA`",`"target_version`":`"99.0.0`",`"percentage`":100}"
    Assert-Eq 404 $badRollout.Status

    $listFlags = Invoke-Api "GET" "/v1/admin/flags"
    Assert-Eq 200 $listFlags.Status
    $listRollouts = Invoke-Api "GET" "/v1/admin/rollouts"
    Assert-Eq 200 $listRollouts.Status
}

# 5. Saga Execution Flows: Happy Path, Replay, Cross-Tenant Correlation, CEL Reject, Force Compensate, Admin Search/Stats
Assert-Test "pix-cashout Happy Path, Idempotent Replay, _flag_variants audit, Cross-Tenant Isolation, & Resume" {
    $idem = "qa-idem-$runId"
    $corr = "qa-corr-$runId"

    $start = Invoke-Api "POST" "/v1/workflows/pix-cashout/executions" -Headers @{
        "Idempotency-Key"  = $idem
        "X-Correlation-Id" = $corr
        "X-Tenant-Id"      = $tenantA
    } -Body '{"account_id":"acc-100","amount":120.0,"pix_key":"qa@ktor-sec.io"}'
    Assert-Eq 202 $start.Status
    $snap = $start.Body | ConvertFrom-Json
    Assert-Eq "WAITING_ASYNC" $snap.status
    Assert-True ($null -ne $snap.context_data._flags.$flagKey) "Expected _flags snapshot"
    Assert-True ($null -ne $snap.context_data._flag_variants.$flagKey) "Expected _flag_variants snapshot"

    # Idempotent replay -> 200 same execution_id
    $replay = Invoke-Api "POST" "/v1/workflows/pix-cashout/executions" -Headers @{
        "Idempotency-Key"  = $idem
        "X-Correlation-Id" = $corr
        "X-Tenant-Id"      = $tenantA
    } -Body '{"account_id":"acc-100","amount":120.0,"pix_key":"qa@ktor-sec.io"}'
    Assert-Eq 200 $replay.Status
    Assert-Eq $snap.execution_id (($replay.Body | ConvertFrom-Json).execution_id)

    # Cross-tenant GET -> 404
    $crossGet = Invoke-Api "GET" "/v1/executions/$($snap.execution_id)" -Headers @{ "X-Tenant-Id" = $tenantB }
    Assert-Eq 404 $crossGet.Status

    # Same X-Correlation-Id in tenantB succeeds!
    $startB = Invoke-Api "POST" "/v1/workflows/pix-cashout/executions" -Headers @{
        "Idempotency-Key"  = "qa-idem-b-$runId"
        "X-Correlation-Id" = $corr
        "X-Tenant-Id"      = $tenantB
    } -Body '{"account_id":"acc-200","amount":80.0,"pix_key":"b@ktor-sec.io"}'
    Assert-Eq 202 $startB.Status

    # Resume tenantA -> COMPLETED
    $resIdem = "res-$runId"
    $resumed = Invoke-Api "POST" "/v1/workflows/resume/$corr" -Headers @{
        "Idempotency-Key" = $resIdem
        "X-Tenant-Id"     = $tenantA
    } -Body '{"event":"SPI_CONFIRMED","data":{"spi_status":"SETTLED"}}'
    Assert-Eq 200 $resumed.Status
    Assert-Eq "COMPLETED" (($resumed.Body | ConvertFrom-Json).status)

    # Duplicate resume idempotency -> 200
    $resDup = Invoke-Api "POST" "/v1/workflows/resume/$corr" -Headers @{
        "Idempotency-Key" = $resIdem
        "X-Tenant-Id"     = $tenantA
    } -Body '{"event":"SPI_CONFIRMED","data":{"spi_status":"SETTLED"}}'
    Assert-Eq 200 $resDup.Status

    # Resume with new key on COMPLETED -> 409
    $resConflict = Invoke-Api "POST" "/v1/workflows/resume/$corr" -Headers @{
        "Idempotency-Key" = "res-new-$runId"
        "X-Tenant-Id"     = $tenantA
    } -Body '{"event":"SPI_CONFIRMED","data":{}}'
    Assert-Eq 409 $resConflict.Status

    # Force compensate tenantB -> COMPENSATED
    $snapB = $startB.Body | ConvertFrom-Json
    $compB = Invoke-Api "POST" "/v1/admin/executions/$($snapB.execution_id)/compensate" -Body '{"reason":"QA verify"}'
    Assert-Eq 200 $compB.Status
    Assert-Eq "COMPENSATED" (($compB.Body | ConvertFrom-Json).status)
}

Assert-Test "pix-refund CEL Rejection (refund_amount > remaining_amount) -> FAILED at REFUND_REJECTED_END" {
    $refund = Invoke-Api "POST" "/v1/workflows/pix-refund/executions" -Headers @{
        "Idempotency-Key" = "ref-$runId"
        "X-Tenant-Id"     = $tenantA
    } -Body '{"original_tx_id":"tx-1","refund_amount":999999.0}'
    Assert-Eq 200 $refund.Status
    $rj = $refund.Body | ConvertFrom-Json
    Assert-Eq "FAILED" $rj.status
    Assert-Eq "REFUND_REJECTED_END" $rj.current_state
}

Assert-Test "Admin Search, Stats, Metrics & Cleanup" {
    $stats = Invoke-Api "GET" "/v1/admin/stats?tenant=$tenantA"
    Assert-Eq 200 $stats.Status
    $sj = $stats.Body | ConvertFrom-Json
    Assert-True ($sj.total -ge 2) "Expected >= 2 executions for $tenantA"

    $search = Invoke-Api "GET" "/v1/admin/executions?query=qa-corr-$runId&limit=10&offset=0"
    Assert-Eq 200 $search.Status
    $arr = $search.Body | ConvertFrom-Json
    Assert-True ($arr.Count -ge 2) "Expected >= 2 matching executions across tenants"

    $metrics = Invoke-Api "GET" "/metrics"
    Assert-True ($metrics.Body -match "ktor_sec_flag_evaluations_total") "Expected Prometheus flag metric"

    $delR = Invoke-Api "DELETE" "/v1/admin/rollouts/pix-cashout?tenant=$tenantA"
    Assert-Eq 200 $delR.Status
    $delF = Invoke-Api "DELETE" "/v1/admin/flags/$flagKey?tenant=$tenantA"
    Assert-Eq 200 $delF.Status
}

Write-Host "`n=== SUMMARY: $passed PASSED, $failed FAILED ===" -ForegroundColor $(if ($failed -eq 0) { "Green" } else { "Red" })
if ($failed -gt 0) { exit 1 }
