$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
$buildDir = Join-Path $PSScriptRoot "build"
$output = Join-Path $buildDir "native_logic.exe"

New-Item -ItemType Directory -Force -Path $buildDir | Out-Null

g++ -O2 -std=c++17 (Join-Path $PSScriptRoot "logic_engine.cpp") -o $output -lodbc32

Write-Output "Built $output"
