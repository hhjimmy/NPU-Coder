# SPDX-License-Identifier: AGPL-3.0-only
param([Parameter(Mandatory)][string]$Ide,
      [string]$Sandbox=(Join-Path (Split-Path $PSScriptRoot) 'build\Sandbox 空间'), [string]$TestJar, [switch]$SkipSmoke, [string]$Zip, [switch]$Semantic)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot
if(!$Zip){$Zip="$root/dist/phase2.1/NPU-Coder-0.2.1-alpha.zip"}
$zip=(Resolve-Path $Zip).Path
$runner="$Sandbox/plugins/alpha-test/lib"
foreach($name in 'config','system','plugins','log','project'){New-Item -ItemType Directory -Force "$Sandbox/$name" | Out-Null}
New-Item -ItemType Directory -Force $runner | Out-Null
if(!$TestJar){ $TestJar="$root/build/test-clion/npucoder.jar" }
if(!(Test-Path "$runner/alpha-test.jar") -or (Get-FileHash $TestJar).Hash -ne (Get-FileHash "$runner/alpha-test.jar").Hash){
    Copy-Item $TestJar "$runner/alpha-test.jar"
}
'int helper(int value);' | Set-Content "$Sandbox/project/phase2_fixture.hpp"
'int f() { return 0; }' | Set-Content "$Sandbox/project/smoke.cpp"
'cmake_minimum_required(VERSION 3.20)', 'project(alpha_smoke LANGUAGES CXX)' | Set-Content "$Sandbox/project/CMakeLists.txt"
$options=@(Get-Content "$Ide/bin/clion64.exe.vmoptions" | Where-Object {$_ -notmatch '^-Xm[sx]'})
$options+= '-Xms128m','-Xmx768m','-Dide.no.platform.update=true','-Dide.experimental.ui.onboarding=false','-Didea.initially.ask.config=never','-Didea.suppress.statistics.report=true','-Didea.trust.all.projects=true','-Dnpucoder.test.diagnostics=true'
if($Semantic){$options += "-Dnpucoder.internal.semantic=true"}
if(!$SkipSmoke){$options += "-Dnpucoder.test.zip=$zip"}
foreach($name in 'config','system','plugins','log'){
    $path=("$Sandbox/$name" -replace '\\','/')
    $options += "-Didea.${name}.path=$path"
}
$vm="$Sandbox/test.vmoptions"
$options | Set-Content $vm -Encoding utf8NoBOM
$old=$env:CLION_VM_OPTIONS
try{
    $env:CLION_VM_OPTIONS=$vm
    $process=Start-Process "$Ide/bin/clion64.exe" -ArgumentList ('"'+(Join-Path $Sandbox 'project')+'"') -WindowStyle Hidden -PassThru
    $process.Id | Set-Content "$Sandbox/pid.txt"
    $process | Select Id,ProcessName,SessionId
}finally{$env:CLION_VM_OPTIONS=$old}



