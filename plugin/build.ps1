# SPDX-License-Identifier: AGPL-3.0-only
param(
  [Parameter(Mandatory)][string]$Ide,
  [Parameter(Mandatory)][string]$KotlinLib,
  [string]$JarTool = 'jar.exe',
  [string]$Output = (Join-Path $PSScriptRoot 'build')
)
$ErrorActionPreference = 'Stop'
New-Item -ItemType Directory -Force "$Output/classes/META-INF" | Out-Null
$cp = ((Get-ChildItem "$Ide/lib" -Filter '*.jar').FullName + @("$KotlinLib/kotlin-stdlib.jar")) -join ';'
$sources = @(Get-ChildItem $PSScriptRoot -Filter '*.kt' | ForEach-Object FullName)
& "$Ide/jbr/bin/java.exe" -Xmx384m -cp "$KotlinLib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -classpath $cp -jvm-target 21 -d "$Output/classes" @sources
if($LASTEXITCODE -ne 0){exit $LASTEXITCODE}
Copy-Item -LiteralPath "$PSScriptRoot/plugin.xml" -Destination "$Output/classes/META-INF/plugin.xml"
& $JarTool --create --file "$Output/npucoder.jar" -C "$Output/classes" .
exit $LASTEXITCODE


