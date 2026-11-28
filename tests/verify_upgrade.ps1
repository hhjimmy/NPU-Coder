# SPDX-License-Identifier: AGPL-3.0-only
param(
  [Parameter(Mandatory)][string]$Ide,
  [string]$Zip,
  [Parameter(Mandatory)][string]$Sandbox,
  [Parameter(Mandatory)][string]$TestJar,
  [Alias("Phase1Install")][string]$PreviousInstall
)
$ErrorActionPreference='Stop'
if(Test-Path -LiteralPath $Sandbox){throw 'Choose a new sandbox path'}
New-Item -ItemType Directory "$Sandbox/plugins" -Force | Out-Null
if($PreviousInstall){Copy-Item -LiteralPath $PreviousInstall -Destination "$Sandbox/plugins" -Recurse}
$log="$Sandbox/log/idea.log"
if(!$Zip){$zip=Join-Path (Split-Path $PSScriptRoot) 'dist/phase2.1/NPU-Coder-0.2.1-alpha.zip'}

function Wait-Log([string]$Pattern, [int]$Seconds){
    $deadline=[DateTime]::UtcNow.AddSeconds($Seconds)
    do {
        if((Test-Path -LiteralPath $log) -and (Select-String -Path $log -Pattern $Pattern -Quiet)){return}
        Start-Sleep -Seconds 2
    }until([DateTime]::UtcNow -gt $deadline)
    throw "Sandbox timeout waiting for $Pattern. See $log"
}

function Stop-Sandbox {
    $sandboxPid=[int](Get-Content "$Sandbox/pid.txt")
    $instance=Get-Process -Id $sandboxPid -ErrorAction SilentlyContinue
    if(!$instance){return}
    if($instance.ProcessName -ne 'clion64'){throw 'Sandbox process identity changed'}
    if($instance.CloseMainWindow()){Wait-Process -Id $sandboxPid -Timeout 12 -ErrorAction SilentlyContinue}
    $instance.Refresh()
    if(!$instance.HasExited){$instance.Kill(); $instance.WaitForExit()}
}

try {
    & "$PSScriptRoot/sandbox.ps1" -Ide $Ide -Sandbox $Sandbox -TestJar $TestJar -Zip $Zip
    Wait-Log 'ZIP pending restart' 120
    Stop-Sandbox
    & "$PSScriptRoot/sandbox.ps1" -Ide $Ide -Sandbox $Sandbox -TestJar $TestJar -Zip $Zip
    Wait-Log 'Loaded custom plugins:.*NPU-Coder \(0\.2\.1-alpha\)' 120
    if(!(Test-Path -LiteralPath "$Sandbox/plugins/alpha-test/lib/alpha-test.jar")){
        Stop-Sandbox
        & "$PSScriptRoot/sandbox.ps1" -Ide $Ide -Sandbox $Sandbox -TestJar $TestJar -Zip $Zip
    }
    Wait-Log 'ALPHA editor PASS|ALPHA smoke FAILED|PHASE2 smoke timed out' 160
    if(!(Select-String -Path $log -Pattern 'ALPHA editor PASS' -Quiet)){throw "Editor validation failed. See $log"}
} finally {
    Stop-Sandbox
}

