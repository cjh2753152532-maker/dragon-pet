$ErrorActionPreference='Stop'
Add-Type -AssemblyName PresentationCore,WindowsBase
$project=Split-Path $PSScriptRoot
$src=Get-Content (Join-Path $project 'pet.ps1') -Raw -Encoding UTF8
$start=$src.IndexOf('function Import-Cutout')
. ([scriptblock]::Create($src.Substring($start,$src.IndexOf('$codexHome',$start)-$start).Replace('(Join-Path $PSScriptRoot $file)','$file')))
$dir=Join-Path $PSScriptRoot 'art'
New-Item -ItemType Directory -Force $dir | Out-Null
function Export-Pose($pose,$name) {
    $encoder=[Windows.Media.Imaging.PngBitmapEncoder]::new()
    $encoder.Frames.Add([Windows.Media.Imaging.BitmapFrame]::Create($pose))
    $stream=[IO.File]::Create((Join-Path $dir "$name.png"))
    try { $encoder.Save($stream) } finally { $stream.Dispose() }
}
Copy-Item (Join-Path $project 'standing-*.png') $dir
Export-Pose (Import-Cutout (Join-Path $project 'held-reference.png') @(0.187,0.084,0.559,0.897)) 'held'
Export-Pose (Import-Cutout (Join-Path $project 'sleep-reference.png') @(0.039,0.095,0.895,0.794)) 'sleep'
Export-Pose (Import-Cutout (Join-Path $project 'peek-reference.png') @(0.211,0,0.571,1) -GreenScreen) 'peek'
