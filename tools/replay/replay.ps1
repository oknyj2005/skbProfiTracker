param([ValidateSet("26.2","26.3")][string]$Version="26.2", [string]$Libraries="D:/pcl/.minecraft/libraries",
    [switch]$Baseline)
$ErrorActionPreference="Stop"
Push-Location $PSScriptRoot
try {
$bin="$env:JAVA_HOME/bin"
$repo=(Resolve-Path ../..).Path
$classes="$repo/versions/$Version-fabric/build/classes/kotlin/main"
$cache="$HOME/.gradle/caches"
$mc="$cache/essential-loom/minecraftMaven/net/minecraft/minecraft-merged-deobf/$Version/minecraft-merged-deobf-$Version.jar"
$libs=& "$PSScriptRoot/libraries.ps1" $Version $Libraries $cache
$folder="$repo/build/settlement-replay/$Version"
$resources="$repo/src/main/resources"
if ($Baseline) {
    $snapshot="$repo/build/settlement-refactor/baseline"
    $classes="$snapshot/$Version"
    $resources="$snapshot/resources"
    $folder="$repo/build/settlement-refactor/old/$Version"
}
$cp=(@($classes,$resources,$mc)+@($libs)) -join ';'
New-Item -ItemType Directory -Force "$folder/classes" | Out-Null
$helpers='GameplayAudit.java','SackForgeReview.java','SkbMod.java','PersistentDataManager.java','real/GuiUtils.java','Fixture.java','Verify.java'
& "$bin/javac.exe" -proc:none -cp "$cp" -d "$folder/classes" @helpers
if($LASTEXITCODE){throw "helpers"}
Push-Location $folder
try {
& "$bin/java.exe" -cp "classes;$cp" Fixture "$classes"
if($LASTEXITCODE){throw "fixture"}
& "$bin/javac.exe" -proc:none -cp "classes;$cp" -d mock "$PSScriptRoot/Screen.java" "$PSScriptRoot/GuiUtils.java" "$PSScriptRoot/UpgradeQA.java" "$PSScriptRoot/Additional.java"
if($LASTEXITCODE){throw "qa"}
& "$bin/java.exe" -cp "mock;classes;$cp" UpgradeQA *> results.log
if($LASTEXITCODE){Get-Content results.log -Tail 15; throw "run"}
Get-Content results.log -Tail 1
if ((Get-Content results.log -Tail 1) -ne "TOTAL 175 FAIL 0") { throw "regression" }
& "$bin/java.exe" -cp "mock;classes;$cp" Additional *> additional.log
Get-Content additional.log -Tail 3
if ($LASTEXITCODE) { throw "additional" }
& "$bin/java.exe" -cp "classes;$cp" Verify *> verify.log
if($LASTEXITCODE){throw "verification"}
Get-Content verify.log | Select-String "expected=" | ForEach-Object Line
& "$bin/javac.exe" -proc:none -cp "mock;classes;$cp" -d mock "$PSScriptRoot/Recheck.java" "$PSScriptRoot/Mixed.java" "$PSScriptRoot/CrossProbe.java" "$PSScriptRoot/ReceiptChecks.java"
if ($LASTEXITCODE) { throw "compile tick replay" }
& "$bin/java.exe" -cp "mock;classes;$cp" Mixed *> mixed.log
Get-Content mixed.log | Select-String "^QA FAIL|^TOTAL" | ForEach-Object Line
if ($LASTEXITCODE -or (Get-Content mixed.log -Tail 1) -ne "TOTAL 18 FAIL 0") { throw "mixed regression" }
& "$bin/java.exe" -cp "mock;classes;$cp" Recheck *> recheck.log
if ($LASTEXITCODE) { throw "tick replay" }
Get-Content recheck.log | Select-String "^QA FAIL|^TOTAL" | ForEach-Object Line
& "$bin/javac.exe" -proc:none -cp "classes;$cp" -d classes "$PSScriptRoot/ClockCheck.java" "$PSScriptRoot/CrossClock.java"
if ($LASTEXITCODE) { throw "compile clock replay" }
& "$bin/java.exe" -cp "classes;$cp" ClockCheck *> real.log
if ($LASTEXITCODE) { throw "clock replay" }
$real = @(Get-Content real.log | Where-Object { $_ -like 'REAL *' })
$real
if ($real.Count -ne 5 -or ($real | Where-Object { $_ -notmatch ' expected=(\d+) Session=\1 Total=\1$' })) {
    throw "clock regression"
}
if ((Get-Content recheck.log -Tail 1) -ne "TOTAL 100 FAIL 0") { throw "tick regression" }
& "$bin/java.exe" -cp "mock;classes;$cp" CrossProbe *> probe.log
if ($LASTEXITCODE) { Get-Content probe.log -Tail 12; throw "cross probe" }
Get-Content probe.log | Select-String "^QA FAIL|^TOTAL" | ForEach-Object Line
& "$bin/java.exe" -cp "classes;$cp" CrossClock *> clock.log
if ($LASTEXITCODE) { Get-Content clock.log -Tail 12; throw "cross clock" }
$clock = @(Get-Content clock.log | Where-Object { $_ -like 'REAL *' })
$clock
if ($clock.Count -ne 10 -or ($clock | Where-Object { $_ -notmatch ' expected=(\d+) Session=\1 Total=\1$' })) {
    throw "cross clock regression"
}
if ((Get-Content probe.log -Tail 1) -ne "TOTAL 81 FAIL 0") { throw "cross regression" }
& "$bin/java.exe" -cp "mock;classes;$cp" ReceiptChecks *> receipts.log
if ($LASTEXITCODE) { Get-Content receipts.log -Tail 14; throw "receipt checks" }
Get-Content receipts.log | Select-String "^QA PASS|^RESET PASS|^BALANCES" | Select-Object -First 6 | ForEach-Object Line
Get-Content receipts.log -Tail 1
if ((Get-Content receipts.log -Tail 1) -ne "BALANCES 64 PASS") { throw "receipt matrix" }
& "$bin/javac.exe" -proc:none -cp "mock;classes;$cp" -d mock "$PSScriptRoot/Follow.java" "$PSScriptRoot/Permutations.java" "$PSScriptRoot/Ordering.java" "$PSScriptRoot/Transitions.java" "$PSScriptRoot/DeliveryRegression.java"
if ($LASTEXITCODE) { throw "compile settlement tests" }
foreach ($suite in 'Follow','Permutations','Ordering','Transitions','DeliveryRegression') {
    $log=$suite.ToLowerInvariant()+'.log'
    & "$bin/java.exe" -cp "mock;classes;$cp" $suite *> $log
    if ($LASTEXITCODE) { Get-Content $log -Tail 15; throw $suite }
    Get-Content $log -Tail 1
}
# Only the live connection lookup is replaced here. Keep real clocks and the actual reset method.
New-Item -ItemType Directory -Force reset | Out-Null
& "$bin/javac.exe" -proc:none -cp "classes;$cp" -d reset "$PSScriptRoot/OfflineScope.java" "$PSScriptRoot/AuditClock.java"
if ($LASTEXITCODE) { throw "compile reset checks" }
Push-Location reset
try {
    & "$bin/java.exe" -cp ".;$cp" OfflineScope "$classes"
    if ($LASTEXITCODE) { throw "offline scope" }
} finally { Pop-Location }
& "$bin/java.exe" -cp "reset;classes;$cp" AuditClock *> audit-clock.log
if ($LASTEXITCODE) { Get-Content audit-clock.log -Tail 12; throw "clock reset checks" }
$audit = @(Get-Content audit-clock.log | Where-Object { $_ -like 'REAL *' })
$audit
if (!$Baseline) {
    & "$bin/javac.exe" -proc:none -cp "mock;classes;$cp" -d mock "$PSScriptRoot/ReportChecks.java"
    if ($LASTEXITCODE) { throw "compile report checks" }
    & "$bin/java.exe" -cp "reset;mock;classes;$cp" ReportChecks *> report.log
    if ($LASTEXITCODE) { Get-Content report.log -Tail 36; throw "report regression" }
    $r2 = 'R2Delivery','R2Compaction','R2Slayer','R2Stash','SettlementEdges','GeminiAudit20261219'
    $sources = $r2 | ForEach-Object { "$PSScriptRoot/$_.java" }
    & "$bin/javac.exe" -proc:none -cp "mock;classes;$cp" -d mock @sources
    if ($LASTEXITCODE) { throw "compile R2 regression" }
    $bad = @()
    foreach ($suite in $r2) {
        & "$bin/java.exe" -cp "reset;mock;classes;$cp" $suite *> "$suite.log"
        if ($LASTEXITCODE) {
            Get-Content "$suite.log" -Tail 12
            $bad += $suite
        } else { Get-Content "$suite.log" -Tail 1 }
    }
    if ($bad.Count) { throw "R2 failed $bad" }
    & "$bin/javac.exe" -proc:none -cp "mock;classes;$cp" -d mock "$PSScriptRoot/Closing.java"
    if ($LASTEXITCODE) { throw "compile closing tests" }
    & "$bin/java.exe" -cp "mock;classes;$cp" Closing *> closing.log
    Get-Content closing.log -Tail 1
    if ($LASTEXITCODE -or (Get-Content closing.log -Tail 1) -ne "TOTAL 7 FAIL 0") {
        Get-Content closing.log -Tail 14
        throw "closing regression"
    }
    if ((Get-Content follow.log -Tail 1) -ne "TOTAL 101 FAIL 0" -or
        (Get-Content permutations.log -Tail 1) -ne "TOTAL 1200 FAIL 0" -or
        (Get-Content ordering.log -Tail 1) -ne "TOTAL 480 FAIL 0" -or
        (Get-Content transitions.log -Tail 1) -ne "TOTAL 14 FAIL 0" -or
        $audit.Count -ne 13 -or ($audit | Where-Object { $_ -notmatch 'expected=(\d+/\d+) got=\1 BZremaining=0 ' })) {
        throw "delivery regression"
    }
}
} finally { Pop-Location }
} finally { Pop-Location }
