param([ValidateSet("26.2","26.3")][string]$v="26.2",[ValidateRange(1,3)][int]$phase=3,
      [string]$Libraries="D:/pcl/.minecraft/libraries")
$ErrorActionPreference="Stop"
$bin="$env:JAVA_HOME/bin"
$repo=(Resolve-Path "$PSScriptRoot/../..").Path
$cache="$HOME/.gradle/caches"
$libs=& "$PSScriptRoot/libraries.ps1" $v $Libraries $cache
$base="$repo/build/settlement-replay/$v"
$mc="$cache/essential-loom/minecraftMaven/net/minecraft/minecraft-merged-deobf/$v/minecraft-merged-deobf-$v.jar"
$cp=(@("$base/mock","$base/classes","$repo/versions/$v-fabric/build/classes/kotlin/main","$repo/versions/$v-fabric/build/classes/java/main","$repo/src/main/resources",$mc)+@($libs)) -join ';'
New-Item -Force -ItemType Directory "$repo/build/audit-fixes/tests/$v" | Out-Null
Push-Location "$repo/build/audit-fixes/tests/$v"
try {
 & "$bin/javac.exe" -proc:none -cp "$cp" -d . "$PSScriptRoot/audit/WorldChangedEvent.java" "$PSScriptRoot/audit/InputHooks.java" "$PSScriptRoot/audit/ClientTickEvent.java" "$PSScriptRoot/audit/FixturePatch.java" "$PSScriptRoot/audit/AuditFixes.java" "$repo/tools/replay/OfflineScope.java"
 if($LASTEXITCODE){throw 'compile'}
 & "$bin/java.exe" -cp "$base/classes;$cp" Fixture "$repo/versions/$v-fabric/build/classes/kotlin/main"
 if($LASTEXITCODE){throw "base fixture"}
 & "$bin/java.exe" -cp ".;$cp" FixturePatch "mock" "$repo/versions/$v-fabric/build/classes/kotlin/main"
 if($LASTEXITCODE){throw 'fixture'}
 & "$bin/java.exe" -cp ".;$cp" OfflineScope "$repo/versions/$v-fabric/build/classes/kotlin/main"
 if($LASTEXITCODE){throw "scope fixture"}
 & "$bin/java.exe" -cp ".;mock;$cp" AuditFixes $phase *> audit.log
 if($LASTEXITCODE){Get-Content audit.log -Tail 15;throw 'audit'}
 Get-Content audit.log | Where-Object {$_ -match '^AUDIT|^FAIL|ERROR|Exception'}
 if ($phase -eq 3) {
    & "$bin/java.exe" -cp ".;mock;$cp" InputHooks *> input.log
    Get-Content input.log -Tail 12
    if ($LASTEXITCODE) { throw "input hooks" }
 }
}finally{Pop-Location}


