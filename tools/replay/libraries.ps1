param([string]$Version, [string]$Libraries, [string]$Cache)
$ErrorActionPreference = 'Stop'
# Resolve Mojang dependencies against the same local metadata used by Loom. The launcher
# may store a renamed library, so also check the matching Gradle module by digest.
$metadata = Get-Content "$Cache/essential-loom/$Version/mojang_minecraft_info.json" -Raw | ConvertFrom-Json
$artifacts = @{}
foreach ($lib in $metadata.libraries) {
    if ($lib.name -match '^com\.mojang:([^:]+):([^:]+)$') {
        $artifacts[$Matches[1]] = $lib
    }
}
foreach ($path in Get-Content "$PSScriptRoot/libraries.txt") {
    if ($path.StartsWith('gradle/')) {
        Join-Path $Cache $path.Substring(7)
    } elseif ($path -match '^com/mojang/(authlib|brigadier|jtracy)/') {
        $name = $Matches[1]
        $lib = $artifacts[$name]
        if ($path -like '*-natives-windows.jar') {
            $lib = $metadata.libraries | Where-Object { $_.name -eq "$($lib.name):natives-windows" }
        }
        $artifact = $lib.downloads.artifact
        $module = $lib.name.Split(':')[2]
        $jar = Join-Path $Libraries $artifact.path
        if (!(Test-Path -LiteralPath $jar)) {
            $fileName = Split-Path $artifact.path -Leaf
            $jar = "$Cache/modules-2/files-2.1/com.mojang/$name/$module/$($artifact.sha1)/$fileName"
        }
        if ((Get-FileHash -LiteralPath $jar -Algorithm SHA1).Hash -ne $artifact.sha1) {
            throw "Unexpected library for $Version ($name)"
        }
        $jar
    } else {
        Join-Path $Libraries $path
    }
}
