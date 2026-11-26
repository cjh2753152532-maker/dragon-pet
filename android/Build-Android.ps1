param(
    [string]$Toolchain = (Join-Path $env:LOCALAPPDATA 'DragonPetAndroidToolchain'),
    [string]$Output = (Join-Path $PSScriptRoot 'build/DragonDesktopPet.apk'),
    [string]$KeyStore = (Join-Path $env:LOCALAPPDATA 'DragonPetAndroidToolchain/dragon-pet.jks')
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName PresentationFramework,PresentationCore,WindowsBase
$root = Split-Path $PSScriptRoot
$androidJar = Get-ChildItem -LiteralPath (Join-Path $Toolchain 'platform') -Recurse -Filter 'android.jar' | Select-Object -First 1 -ExpandProperty FullName
$tool = Split-Path (Get-ChildItem -LiteralPath (Join-Path $Toolchain 'build-tools') -Recurse -Filter 'aapt2.exe' | Select-Object -First 1 -ExpandProperty FullName)
$jvm = Split-Path (Get-ChildItem -LiteralPath (Join-Path $Toolchain 'jdk') -Recurse -Filter 'javac.exe' | Select-Object -First 1 -ExpandProperty FullName)
$env:JAVA_HOME = Split-Path $jvm
$stage = Join-Path $env:TEMP ('dragon-apk-'+[guid]::NewGuid().ToString('N'))
$assets = Join-Path $stage 'assets'
$classes = Join-Path $stage 'classes'
$resources = Join-Path $stage 'res'
foreach ($folder in @($assets,$classes,$resources)) { New-Item -ItemType Directory -Path $folder -Force | Out-Null }
Copy-Item -Path (Join-Path $PSScriptRoot 'res/*') -Destination $resources -Recurse -Force
$launcherIcon = Join-Path $resources 'drawable-nodpi'
New-Item -ItemType Directory -Path $launcherIcon -Force | Out-Null
$icon = [IO.BinaryReader]::new([IO.File]::OpenRead((Join-Path $root 'dragon-tray.ico')))
try {
    $icon.BaseStream.Position = 4
    $count = $icon.ReadUInt16()
    for ($i=0; $i -lt $count; $i++) {
        $icon.BaseStream.Position = 6+16*$i
        $width = $icon.ReadByte()
        if ($width -ne 128) { continue }
        $icon.BaseStream.Position += 7
        $size = $icon.ReadInt32()
        $icon.BaseStream.Position = $icon.ReadInt32()
        [IO.File]::WriteAllBytes((Join-Path $launcherIcon 'dragon.png'),$icon.ReadBytes($size))
        break
    }
} finally { $icon.Dispose() }

$windowsSource = [IO.File]::ReadAllText((Join-Path $root 'pet.ps1'))
$start = $windowsSource.IndexOf('function Import-Cutout')
$end = $windowsSource.IndexOf('$codexHome',$start)
$cutout = $windowsSource.Substring($start,$end-$start).Replace('(Join-Path $PSScriptRoot $file)','$file')
. ([scriptblock]::Create($cutout))
function Save-Asset($image,[string]$name) {
    $encoder = [Windows.Media.Imaging.PngBitmapEncoder]::new()
    $encoder.Frames.Add([Windows.Media.Imaging.BitmapFrame]::Create($image))
    $stream = [IO.File]::Create((Join-Path $assets $name))
    try { $encoder.Save($stream) } finally { $stream.Dispose() }
}
Save-Asset (Import-Cutout (Join-Path $root 'sleep-reference.png') @(0.039,0.095,0.895,0.794)) 'sleep.png'
Save-Asset (Import-Cutout (Join-Path $root 'held-reference.png') @(0.187,0.084,0.559,0.897)) 'held.png'
Save-Asset (Import-Cutout (Join-Path $root 'peek-reference.png') @(0.211,0,0.571,1) -GreenScreen) 'peek.png'
Save-Asset (Import-Cutout (Join-Path $root 'bubble-reference.png') @(0.012,0.12,0.98,0.83)) 'cloud.png'
foreach ($file in @('standing-hair-base.png','standing-wing-left.png','standing-wing-right.png',
    'motion-standing.png','motion-held.png','motion-sleep.png','motion-peek.png')) {
    Copy-Item -LiteralPath (Join-Path $root $file) -Destination $assets -Force
}

function Invoke-BuildTool([string]$program,[string[]]$params) {
    & $program @params
    if ($LASTEXITCODE -ne 0) { throw "$(Split-Path $program -Leaf) failed ($LASTEXITCODE)" }
}

$compiled = Join-Path $stage 'resources.zip'
$rawApk = Join-Path $stage 'raw.apk'
$aligned = Join-Path $stage 'aligned.apk'
$jar = Join-Path $stage 'classes.jar'
$generated = Join-Path $stage 'generated'
$manifest = Join-Path $stage 'AndroidManifest.xml'
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'AndroidManifest.xml') -Destination $manifest
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'src') -Destination (Join-Path $stage 'src') -Recurse
$signed = Join-Path $stage 'DragonDesktopPet.apk'
Invoke-BuildTool (Join-Path $tool 'aapt2.exe') @('compile','--dir',$resources,'-o',$compiled)
Invoke-BuildTool (Join-Path $tool 'aapt2.exe') @('link','-I',$androidJar,'--manifest',$manifest,
    '--java',$generated,'-A',$assets,'-o',$rawApk,$compiled)
$javaFiles = @(Get-ChildItem (Join-Path $stage 'src'),$generated -Recurse -Filter '*.java' | Select-Object -ExpandProperty FullName)
Invoke-BuildTool (Join-Path $jvm 'javac.exe') (@('-encoding','UTF-8','-source','8','-target','8','-classpath',$androidJar,'-d',$classes)+$javaFiles)
Invoke-BuildTool (Join-Path $jvm 'jar.exe') @('cf',$jar,'-C',$classes,'.')
Invoke-BuildTool (Join-Path $tool 'd8.bat') @('--lib',$androidJar,'--min-api','26','--output',$stage,$jar)
Push-Location -LiteralPath $stage
try { Invoke-BuildTool (Join-Path $jvm 'jar.exe') @('uf',$rawApk,'classes.dex') } finally { Pop-Location }
Invoke-BuildTool (Join-Path $tool 'zipalign.exe') @('-f','-P','16','4',$rawApk,$aligned)
if (!$env:DRAGON_PET_ANDROID_STORE_PASSWORD) { $env:DRAGON_PET_ANDROID_STORE_PASSWORD = 'android' }
if (!(Test-Path -LiteralPath $KeyStore)) {
    Invoke-BuildTool (Join-Path $jvm 'keytool.exe') @('-genkeypair','-keystore',$KeyStore,
        '-storepass:env','DRAGON_PET_ANDROID_STORE_PASSWORD','-alias','dragon-pet','-keyalg','RSA',
        '-keysize','3072','-validity','10000','-dname','CN=Dragon Desktop Pet')
}
Invoke-BuildTool (Join-Path $tool 'apksigner.bat') @('sign','--ks',$KeyStore,'--ks-key-alias','dragon-pet',
    '--ks-pass','env:DRAGON_PET_ANDROID_STORE_PASSWORD','--out',$signed,$aligned)
Invoke-BuildTool (Join-Path $tool 'apksigner.bat') @('verify','--verbose',$signed)
Invoke-BuildTool (Join-Path $tool 'aapt2.exe') @('dump','badging',$signed)


New-Item -ItemType Directory -Path (Split-Path $Output) -Force | Out-Null
Copy-Item -LiteralPath $signed -Destination $Output -Force
Get-Item -LiteralPath $Output