param([string]$Output = (Join-Path $PSScriptRoot 'DragonDesktopPet.exe'))
$ErrorActionPreference = 'Stop'
$compiler = Join-Path $env:WINDIR 'Microsoft.NET/Framework64/v4.0.30319/csc.exe'
if (!(Test-Path -LiteralPath $compiler)) { throw 'The Windows .NET Framework C# compiler was not found.' }
$build = Join-Path $env:TEMP ('dragon-pet-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $build | Out-Null
$zip = Join-Path $build 'payload.zip'
$assets = @(
    'pet.ps1', 'dragon-front-v2.png', 'bubble-windows-lavender.png', 'held-reference.png',
    'peek-reference.png', 'sleep-reference.png', 'wind-reference.png', 'dragon-tray.ico',
    'standing-hair-base.png', 'standing-wing-left.png', 'standing-wing-right.png',
    'motion-standing.png', 'motion-held.png', 'motion-sleep.png', 'motion-peek.png'
)
Compress-Archive -LiteralPath ($assets | ForEach-Object { Join-Path $PSScriptRoot $_ }) -DestinationPath $zip
$icon = Join-Path $PSScriptRoot 'dragon-tray.ico'
$launcher = Join-Path $PSScriptRoot 'Launcher.cs'
& $compiler /nologo /target:winexe /optimize+ /r:System.Windows.Forms.dll /r:System.IO.Compression.dll /r:System.IO.Compression.FileSystem.dll "/win32icon:$icon" "/resource:$zip,PetPayload" "/out:$Output" $launcher
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
Get-Item -LiteralPath $Output
