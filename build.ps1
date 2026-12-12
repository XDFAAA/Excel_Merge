param(
    [string]$DataGripPath = '',
    [switch]$SkipTests
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$projectRoot = $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($DataGripPath)) {
    $candidates = @(Get-ChildItem -Path 'C:\Program Files\JetBrains' -Directory -Filter 'DataGrip*' -ErrorAction SilentlyContinue |
        Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'build.txt') } |
        Sort-Object Name -Descending)
    if ($candidates.Count -gt 0) {
        $DataGripPath = $candidates[0].FullName
    } else {
        $DataGripPath = 'C:\Program Files\JetBrains\DataGrip 2026.3.1'
    }
}
$DataGripPath = (Resolve-Path -LiteralPath $DataGripPath).Path
$java = Join-Path $DataGripPath 'jbr\bin\java.exe'
$build = (Get-Content -LiteralPath (Join-Path $DataGripPath 'build.txt') -Raw).Trim()
if ($build -notmatch '^DB-(\d+)\.' -or [int]$Matches[1] -lt 261) {
    throw "This plugin requires DataGrip 2026.1+ (DB-261.* or newer). Found $build."
}
Write-Host "Building against DataGrip at $DataGripPath ($build)."

$appLibraries = @(
    'lib'
    'plugins\DatabaseTools\lib'
    'plugins\grid-plugin\lib'
) | ForEach-Object {
    Get-ChildItem -LiteralPath (Join-Path $DataGripPath $_) -Recurse -File -Filter '*.jar'
}
$excelPath = Join-Path $DataGripPath 'plugins\grid-loader-xls\grape\grapes'
$excelLibraries = Get-ChildItem -LiteralPath $excelPath -Recurse -File -Filter '*.jar'
if (-not ($excelLibraries.Name | Where-Object { $_ -like 'poi-ooxml-*.jar' })) {
    throw 'The Apache POI libraries bundled with this DataGrip installation were not found.'
}

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

function New-PosixZip {
    param(
        [Parameter(Mandatory)][string]$SourceDirectory,
        [Parameter(Mandatory)][string]$DestinationZip
    )
    $root = (Resolve-Path -LiteralPath $SourceDirectory).Path.TrimEnd('\', '/')
    if (Test-Path -LiteralPath $DestinationZip) {
        Remove-Item -LiteralPath $DestinationZip -Force
    }
    $zip = [IO.Compression.ZipFile]::Open($DestinationZip, [IO.Compression.ZipArchiveMode]::Create)
    try {
        $files = Get-ChildItem -LiteralPath $root -Recurse -File | Sort-Object FullName
        foreach ($file in $files) {
            $entryName = $file.FullName.Substring($root.Length + 1) -replace '\\', '/'
            [IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
                $zip, $file.FullName, $entryName, [IO.Compression.CompressionLevel]::Optimal
            ) | Out-Null
        }
    }
    finally {
        $zip.Dispose()
    }
}
$stage = Join-Path $projectRoot ('.build\package-' + [guid]::NewGuid().ToString('N'))
$classes = Join-Path $stage 'classes'
$testClasses = Join-Path $stage 'test-classes'
$packageRoot = Join-Path $stage 'package'
$pluginLibraries = Join-Path $packageRoot 'excel-merge\lib'
$dist = Join-Path $projectRoot 'dist'
New-Item -ItemType Directory -Force -Path $classes, $pluginLibraries, $dist | Out-Null

try {
    $source = Get-ChildItem -LiteralPath (Join-Path $projectRoot 'src\main\java') -Recurse -File -Filter '*.java'
    $classPath = (($appLibraries + $excelLibraries).FullName -replace '\\', '/') -join ';'
    $sourceArguments = $source.FullName | ForEach-Object { '"' + ($_ -replace '\\', '/') + '"' }
    $arguments = @(
        '--release', '25', '-encoding', 'UTF-8', '-proc:none'
        '-cp', ('"' + $classPath + '"')
        '-d', ('"' + ($classes -replace '\\', '/') + '"')
        $sourceArguments
    )
    $argFile = Join-Path $stage 'javac.args'
    [IO.File]::WriteAllLines($argFile, [string[]]$arguments, [Text.UTF8Encoding]::new($false))
    & $java '-m' 'jdk.compiler/com.sun.tools.javac.Main' "@$argFile"
    if ($LASTEXITCODE -ne 0) {
        throw "Compilation failed with exit code $LASTEXITCODE."
    }

    $testRoot = Join-Path $projectRoot 'src\test\java'
    if (-not $SkipTests -and (Test-Path -LiteralPath $testRoot)) {
        $testSource = @(Get-ChildItem -LiteralPath $testRoot -Recurse -File -Filter '*.java')
        if ($testSource.Count -gt 0) {
            New-Item -ItemType Directory -Force -Path $testClasses | Out-Null
            $testClassPath = (($classes -replace '\\', '/') + ';' + $classPath)
            $testSourceArguments = $testSource.FullName | ForEach-Object { '"' + ($_ -replace '\\', '/') + '"' }
            $testCompileArgs = @(
                '--release', '25', '-encoding', 'UTF-8', '-proc:none'
                '-cp', ('"' + $testClassPath + '"')
                '-d', ('"' + ($testClasses -replace '\\', '/') + '"')
                $testSourceArguments
            )
            $testCompileArgFile = Join-Path $stage 'javac-test.args'
            [IO.File]::WriteAllLines($testCompileArgFile, [string[]]$testCompileArgs, [Text.UTF8Encoding]::new($false))
            & $java '-m' 'jdk.compiler/com.sun.tools.javac.Main' "@$testCompileArgFile"
            if ($LASTEXITCODE -ne 0) {
                throw "Test compilation failed with exit code $LASTEXITCODE."
            }

            $stageName = [IO.Path]::GetFileName($stage)
            $relClasses = ".build/$stageName/classes"
            $relTestClasses = ".build/$stageName/test-classes"
            $runClassPath = ($relTestClasses + ';' + $relClasses + ';' + $classPath)
            $testRunArgFile = Join-Path $stage 'java-test.args'
            [IO.File]::WriteAllLines($testRunArgFile, [string[]]@(
                '-cp', ('"' + $runClassPath + '"')
                'local.excelmerge.TestRunner'
            ), [Text.UTF8Encoding]::new($false))
            Push-Location -LiteralPath $projectRoot
            try {
                & $java "@$testRunArgFile"
            }
            finally {
                Pop-Location
            }
            if ($LASTEXITCODE -ne 0) {
                throw "Unit tests failed with exit code $LASTEXITCODE."
            }
        }
    }

    $metadata = Join-Path $projectRoot 'src\main\resources\META-INF'
    $descriptor = [xml](Get-Content -LiteralPath (Join-Path $metadata 'plugin.xml') -Encoding UTF8 -Raw)
    $version = $descriptor.'idea-plugin'.version
    Copy-Item -LiteralPath $metadata -Destination $classes -Recurse
    New-PosixZip -SourceDirectory $classes -DestinationZip (Join-Path $pluginLibraries 'excel-merge.jar')
    Copy-Item -LiteralPath $excelLibraries.FullName -Destination $pluginLibraries

    $archive = Join-Path $stage 'excel-merge.zip'
    New-PosixZip -SourceDirectory $packageRoot -DestinationZip $archive
    $destination = Join-Path $dist "excel-merge-datagrip-$version.zip"
    Move-Item -LiteralPath $archive -Destination $destination -Force
    Get-Item -LiteralPath $destination
}
finally {
    $buildRoot = (Resolve-Path -LiteralPath (Join-Path $projectRoot '.build')).Path
    $resolvedStage = (Resolve-Path -LiteralPath $stage).Path
    if ([IO.Path]::GetDirectoryName($resolvedStage) -eq $buildRoot -and
            [IO.Path]::GetFileName($resolvedStage) -match '^package-[0-9a-f]{32}$') {
        Remove-Item -LiteralPath $resolvedStage -Recurse -Force
    }
}
