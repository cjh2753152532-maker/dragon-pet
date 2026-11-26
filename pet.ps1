param([switch]$Check, [switch]$PreviewMenu, [string]$PreviewPath, [ValidateSet('Free','Left','Right')][string]$PreviewSide = 'Free', [ValidateRange(60,150)][int]$PreviewScale = 100)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName PresentationFramework, PresentationCore, WindowsBase, System.Windows.Forms

function Import-Cutout($file, $bounds, [switch]$GreenScreen) {
    $source = [Windows.Media.Imaging.BitmapImage]::new([uri](Join-Path $PSScriptRoot $file))
    $rect = [Windows.Int32Rect]::new(
        [int]($source.PixelWidth * $bounds[0]), [int]($source.PixelHeight * $bounds[1]),
        [int]($source.PixelWidth * $bounds[2]), [int]($source.PixelHeight * $bounds[3]))
    $crop = [Windows.Media.Imaging.CroppedBitmap]::new($source, $rect)
    $scale = 480.0 / $crop.PixelWidth
    $small = [Windows.Media.Imaging.TransformedBitmap]::new($crop, [Windows.Media.ScaleTransform]::new($scale,$scale))
    $bitmap = [Windows.Media.Imaging.FormatConvertedBitmap]::new($small,[Windows.Media.PixelFormats]::Bgra32,$null,0)
    $width = $bitmap.PixelWidth
    $height = $bitmap.PixelHeight
    $pixels = [byte[]]::new($width * $height * 4)
    $bitmap.CopyPixels($pixels, $width * 4, 0)
    if ($GreenScreen) {
        for ($i = 0; $i -lt $pixels.Length; $i += 4) {
            $green = [int]$pixels[$i+1]
            $other = [Math]::Max([int]$pixels[$i], [int]$pixels[$i+2])
            $spill = $green - $other
            if ($spill -gt 25) {
                $pixels[$i+3] = [byte][Math]::Max(0, 255 - 2*$spill)
                $pixels[$i+1] = [byte]$other
            }
        }
        return [Windows.Media.Imaging.BitmapSource]::Create($width,$height,96,96,[Windows.Media.PixelFormats]::Bgra32,$null,$pixels,$width*4)
    }
    $queue = [Collections.Generic.Queue[int]]::new()
    for ($x=0; $x -lt $width; $x++) {
        $queue.Enqueue($x)
        $queue.Enqueue(($height-1)*$width+$x)
    }
    for ($y=1; $y -lt $height-1; $y++) {
        $queue.Enqueue($y*$width)
        $queue.Enqueue($y*$width+$width-1)
    }
    while ($queue.Count) {
        $i = $queue.Dequeue()
        $p = $i * 4
        if (!$pixels[$p+3] -or $pixels[$p] -lt 242 -or $pixels[$p+1] -lt 242 -or $pixels[$p+2] -lt 242) { continue }
        if ([Math]::Abs([int]$pixels[$p]-[int]$pixels[$p+1]) -gt 8 -or
            [Math]::Abs([int]$pixels[$p+2]-[int]$pixels[$p+1]) -gt 8) { continue }
        $pixels[$p+3] = 0
        $x = $i % $width
        if ($x -gt 0) { $queue.Enqueue($i-1) }
        if ($x -lt $width-1) { $queue.Enqueue($i+1) }
        if ($i -ge $width) { $queue.Enqueue($i-$width) }
        if ($i -lt $width*($height-1)) { $queue.Enqueue($i+$width) }
    }
    return [Windows.Media.Imaging.BitmapSource]::Create($width,$height,96,96,[Windows.Media.PixelFormats]::Bgra32,$null,$pixels,$width*4)
}

$codexHome = $env:CODEX_HOME
if (!$codexHome) { $codexHome = Join-Path $env:USERPROFILE '.codex' }
$sessions = Join-Path $codexHome 'sessions'
$cache = @{}

function Read-Metrics($file) {
    $share = [IO.FileShare]::ReadWrite -bor [IO.FileShare]::Delete
    $stream = [IO.File]::Open($file.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,$share)
    try {
        $offset = [Math]::Max(0, $stream.Length - 8388608)
        [void]$stream.Seek($offset,[IO.SeekOrigin]::Begin)
        $reader = [IO.StreamReader]::new($stream)
        if ($offset) { [void]$reader.ReadLine() }
        $total = $null
        if (!$offset) { $total = 0L }
        $active = $null
        $round = $null
        $quota = $null
        while (!$reader.EndOfStream) {
            $line = $reader.ReadLine()
            if ($line -notmatch '"type"\s*:\s*"(token_count|task_started|task_complete|turn_aborted)"') { continue }
            try { $event = ConvertFrom-Json -InputObject $line } catch { continue }
            if ($event.type -ne 'event_msg') { continue }
            $p = $event.payload
            $time = [datetimeoffset]$event.timestamp
            switch ($p.type) {
                'task_started' {
                    $active = $null
                    if ((!$p.root_turn_id -or $p.root_turn_id -eq $p.turn_id) -and
                        (!$p.turn_attribution.turn_trigger -or $p.turn_attribution.turn_trigger -in @('composer','user'))) {
                        $active = @{ Id=$p.turn_id; Input=0L; Cached=0L; Output=0L; Seen=$false }
                    }
                }
                'token_count' {
                    $limits = $p.rate_limits
                    if ($limits.limit_id -eq 'codex' -or !$limits.limit_id) {
                        foreach ($window in @($limits.primary, $limits.secondary)) {
                            if ($window.window_minutes -eq 300 -and $null -ne $window.used_percent) {
                                $quota = @{ Time=$time; Used=[double]$window.used_percent; Reset=$window.resets_at }
                            }
                        }
                    }
                    $usage = $p.info.total_token_usage
                    $last = $p.info.last_token_usage
                    if ($null -eq $usage.total_tokens) { continue }
                    $next = [long]$usage.total_tokens
                    if ($null -ne $active -and $null -ne $last.total_tokens -and
                        ($null -eq $total -or $next -gt $total -or ($next -lt $total -and $next -gt 0))) {
                        $active.Input += [long]$last.input_tokens
                        $active.Cached += [long]$last.cached_input_tokens
                        $active.Output += [long]$last.output_tokens
                        $active.Seen = $true
                    }
                    $total = $next
                }
                'task_complete' {
                    if ($null -ne $active -and $active.Id -eq $p.turn_id) {
                        if ($active.Seen) {
                            $round = @{ Time=$time; Input=$active.Input; Cached=$active.Cached; Output=$active.Output }
                        }
                        $active = $null
                    }
                }
                'turn_aborted' {
                    if (!$p.turn_id -or $active.Id -eq $p.turn_id) { $active = $null }
                }
            }
        }
        return @{ Round=$round; Quota=$quota }
    } finally { $stream.Dispose() }
}

function Get-Metrics {
    $round = $null
    $quota = $null
    $files = @(Get-ChildItem -LiteralPath $sessions -Recurse -File -Filter 'rollout-*.jsonl' -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTimeUtc -Descending | Select-Object -First 24)
    $seen = @{}
    foreach ($file in $files) {
        $key = $file.FullName
        $seen[$key] = $true
        $stamp = "$($file.Length):$($file.LastWriteTimeUtc.Ticks)"
        if (!$cache.ContainsKey($key) -or $cache[$key].Stamp -ne $stamp) {
            try {
                $cache[$key] = @{ Stamp=$stamp; Metrics=(Read-Metrics $file) }
            } catch { continue }
        }
        $metrics = $cache[$key].Metrics
        if ($metrics.Round -and (!$round -or $metrics.Round.Time -gt $round.Time)) { $round = $metrics.Round }
        if ($metrics.Quota -and (!$quota -or $metrics.Quota.Time -gt $quota.Time)) { $quota = $metrics.Quota }
    }
    foreach ($key in @($cache.Keys)) {
        if (!$seen.ContainsKey($key)) { $cache.Remove($key) }
    }
    return @{ Round=$round; Quota=$quota }
}

[Windows.Media.RenderOptions]::ProcessRenderMode = [Windows.Interop.RenderMode]::SoftwareOnly

[xml]$layout = @'
<Window xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml"
        Width="331" Height="365" WindowStyle="None" ResizeMode="NoResize"
        AllowsTransparency="True" Background="Transparent" Topmost="True"
        ShowInTaskbar="False" Title="ChatGPT 桌宠">
  <Window.Resources>
    <Style x:Key="BubbleButton" TargetType="Button">
      <Setter Property="FontSize" Value="10"/>
      <Setter Property="Foreground" Value="#372646"/>
      <Setter Property="Background" Value="#F8F3FC"/>
      <Setter Property="BorderBrush" Value="#D8CAEA"/>
      <Setter Property="Padding" Value="4,1"/>
      <Setter Property="Margin" Value="1"/>
      <Setter Property="Height" Value="21"/>
      <Setter Property="Cursor" Value="Hand"/>
    </Style>
  </Window.Resources>
  <Viewbox Stretch="Fill">
  <Canvas Name="Scene" Width="331" Height="365">
    <Canvas Name="Bubble" Width="365" Height="156" Canvas.Left="57" Canvas.Top="39">
      <Canvas.RenderTransform><ScaleTransform ScaleX="0.75" ScaleY="0.75"/></Canvas.RenderTransform>
      <Image Name="Cloud" Width="365" Height="156" Stretch="Fill"/>
    <StackPanel Name="BubbleText" Width="272" Canvas.Left="46" Canvas.Top="29" IsHitTestVisible="False"
                TextBlock.FontFamily="Microsoft YaHei UI" TextBlock.TextAlignment="Center">
      <TextBlock Name="Total" FontSize="16" FontWeight="SemiBold" Foreground="#281D35"/>
      <TextBlock Name="Detail" FontSize="11" Margin="0,2,0,0" Foreground="#53465F"/>
      <TextBlock Name="Quota" FontSize="13" FontWeight="SemiBold" Margin="0,5,0,0" Foreground="#473158"/>
      <ProgressBar Name="Meter" Width="130" Height="4" Maximum="100" Margin="0,4,0,0"
                   Background="#EBE3F6" Foreground="#8865B8" BorderThickness="0"/>
      <TextBlock Name="Reset" FontSize="10" Margin="0,3,0,0" Foreground="#53465F"/>
    </StackPanel>
    <StackPanel Name="BubbleMenu" Width="272" Canvas.Left="46" Canvas.Top="22" Visibility="Collapsed"
                Background="Transparent" TextBlock.FontFamily="Microsoft YaHei UI">
      <StackPanel Orientation="Horizontal" HorizontalAlignment="Center">
        <TextBlock Text="桌宠大小" FontSize="11" FontWeight="SemiBold" Foreground="#473158" Margin="0,0,16,0"/>
        <CheckBox Name="PreventSleep" Content="防睡眠模式" FontSize="11" Foreground="#473158" Padding="3,0,0,0"/>
      </StackPanel>
      <StackPanel Orientation="Horizontal" HorizontalAlignment="Center" Margin="0,2,0,2">
        <Slider Name="ZoomSlider" Width="195" Height="21" Minimum="60" Maximum="150" Value="100"
                TickFrequency="1" IsSnapToTickEnabled="True" IsMoveToPointEnabled="True"
                SmallChange="1" LargeChange="5" AutomationProperties.Name="桌宠大小"/>
        <TextBlock Name="ZoomValue" Width="40" VerticalAlignment="Center" Margin="6,0,0,0"
                   FontSize="11" FontWeight="Bold" Foreground="#473158"/>
      </StackPanel>
      <StackPanel Orientation="Horizontal" HorizontalAlignment="Center">
        <Button Name="RefreshUsage" Content="刷新" Style="{StaticResource BubbleButton}"/>
        <Button Name="OpenUsage" Content="用量设置" Style="{StaticResource BubbleButton}"/>
        <Button Name="CloseMenu" Content="返回" Style="{StaticResource BubbleButton}"/>
        <Button Name="SleepNow" Content="立即睡觉" Style="{StaticResource BubbleButton}"/>
        <Button Name="HidePet" Content="隐藏" Style="{StaticResource BubbleButton}"/>
        <Button Name="ClosePet" Content="退出" Style="{StaticResource BubbleButton}"/>
      </StackPanel>
    </StackPanel>
    </Canvas>
    <Image Name="Wind" Width="126" Height="72" Canvas.Top="207" IsHitTestVisible="False" Opacity="0" RenderTransformOrigin="0.5,0.5"/>
    <Image Name="PreviousPose" Height="229" Canvas.Top="131" IsHitTestVisible="False" Visibility="Collapsed" RenderTransformOrigin="0.5,1"/>
    <Image Name="Dragon" Width="166" Height="229" Canvas.Left="0" Canvas.Top="131" RenderTransformOrigin="0.5,1">
      <Image.RenderTransform><TranslateTransform/></Image.RenderTransform>
    </Image>
    <Image Name="SleepingPose" Width="213" Height="194" Canvas.Top="165" Opacity="0" IsHitTestVisible="False" RenderTransformOrigin="0.5,1"/>
    <Image Name="HeldPose" Width="157.3" Height="261.8" Canvas.Top="96.2" Opacity="0" IsHitTestVisible="False" RenderTransformOrigin="0.5,0.22"/>
    <Image Name="UpperGrip" Height="229" Canvas.Top="131" IsHitTestVisible="False" Opacity="0" RenderTransformOrigin="0.5,1"/>
    <Image Name="LowerGrip" Height="229" Canvas.Top="131" IsHitTestVisible="False" Opacity="0" RenderTransformOrigin="0.5,1"/>
  </Canvas>
  </Viewbox>
</Window>
'@
$window = [Windows.Markup.XamlReader]::Load([Xml.XmlNodeReader]::new($layout))
$dragon = $window.FindName('Dragon')
$scene = $window.FindName('Scene')
$previousPose = $window.FindName('PreviousPose')
$wind = $window.FindName('Wind')
$wind.Source = Import-Cutout 'wind-reference.png' @(0,0.223,1,0.558)
$sleepingPose = $window.FindName('SleepingPose')
$sleepingPose.Source = Import-Cutout 'sleep-reference.png' @(0.039,0.095,0.895,0.794)
$heldPose = $window.FindName('HeldPose')
$heldPose.Source = Import-Cutout 'held-reference.png' @(0.187,0.084,0.559,0.897)
$upperGrip = $window.FindName('UpperGrip')
$lowerGrip = $window.FindName('LowerGrip')
$cloud = $window.FindName('Cloud')
$bubble = $window.FindName('Bubble')
$bubbleText = $window.FindName('BubbleText')
$bubbleMenu = $window.FindName('BubbleMenu')
$zoomSlider = $window.FindName('ZoomSlider')
$zoomValue = $window.FindName('ZoomValue')
$peek = Import-Cutout 'peek-reference.png' @(0.211,0,0.571,1) -GreenScreen
$pet = @{ Zoom=100; Side='Free'; BubbleLeft=$false; Drag=$null; MenuOpen=$false; Idle=$false; Held=$false; LastTouch=[datetime]::UtcNow; LagClock=[datetime]::MinValue; LastMouseX=0; AdjustingZoom=$false; PreventSleep=$false; WingFrame=$null }
$dragon.Source = Import-Cutout 'dragon-front-v2.png' @(0.024,0.050,0.356,0.855)
$front = $dragon.Source
$pet.WingFrame = $front
$cloud.Source = Import-Cutout 'bubble-reference.png' @(0.012,0.12,0.98,0.83)
$totalLabel = $window.FindName('Total')
$detail = $window.FindName('Detail')
$quotaLabel = $window.FindName('Quota')
$meter = $window.FindName('Meter')
$reset = $window.FindName('Reset')

function Start-PetAnimation($target, $property, [double]$from, [double]$to) {
    $motion = [Windows.Media.Animation.DoubleAnimation]::new(
        $from,$to,[Windows.Duration]::new([timespan]::FromMilliseconds(180)))
    $ease = [Windows.Media.Animation.CubicEase]::new()
    $ease.EasingMode = 'EaseOut'
    $motion.EasingFunction = $ease
    $motion.FillBehavior = 'Stop'
    $target.SetValue($property,$to)
    $target.BeginAnimation($property,$motion)
}

function Start-PetSequence($target, $property, [double[]]$frames) {
    $motion = [Windows.Media.Animation.DoubleAnimationUsingKeyFrames]::new()
    $motion.FillBehavior = 'Stop'
    $ease = [Windows.Media.Animation.CubicEase]::new()
    $ease.EasingMode = 'EaseOut'
    for ($i = 0; $i -lt $frames.Count; $i += 2) {
        $time = [Windows.Media.Animation.KeyTime]::FromTimeSpan([timespan]::FromMilliseconds($frames[$i]))
        $frame = [Windows.Media.Animation.EasingDoubleKeyFrame]::new($frames[$i+1],$time,$ease)
        $motion.KeyFrames.Add($frame)
    }
    $target.SetValue($property,$frames[$frames.Count-1])
    $target.BeginAnimation($property,$motion)
}

function Add-PetSlide($image, [int]$mirror) {
    $transform = [Windows.Media.TransformGroup]::new()
    $transform.Children.Add([Windows.Media.ScaleTransform]::new($mirror,1))
    $translation = [Windows.Media.TranslateTransform]::new()
    $transform.Children.Add($translation)
    $image.RenderTransform = $transform
    return $translation
}

function Start-DockSequence([int]$direction, [double]$dragonX, $slide, [bool]$dash) {
    $opacity = [Windows.UIElement]::OpacityProperty
    $x = [Windows.Media.TranslateTransform]::XProperty
    $width = $dragon.Width
    $peekScale = $dragon.Height/229.0
    if ($dash) {
        $previousPose.Source = $front
        $previousPose.Width = 166
        $dashX = 0
        $windX = 16
        if ($direction -eq 1) {
            $dashX = $scene.Width - 166
            $windX = $scene.Width - $wind.Width - 16
        }
        [Windows.Controls.Canvas]::SetLeft($previousPose,$dashX)
        [Windows.Controls.Canvas]::SetLeft($wind,$windX)
        $previousPose.Visibility = 'Visible'
        $dashSlide = Add-PetSlide $previousPose 1
        $windSlide = Add-PetSlide $wind $direction
        Start-PetSequence $dashSlide $x @(0,(-28*$direction),125,(177*$direction))
        Start-PetSequence $previousPose $opacity @(0,1,85,1,130,0)
        Start-PetSequence $windSlide $x @(0,(-60*$direction),95,(-60*$direction),280,(10*$direction))
        Start-PetSequence $wind $opacity @(0,0,60,0,115,0.95,180,0.8,285,0)
    }

    # Anchor the two hands at the edge while the rest of the pose moves out from behind it.
    $hands = @(
        @{ Image=$upperGrip; Center=0.474; Start=245; End=480 },
        @{ Image=$lowerGrip; Center=0.587; Start=291; End=510 }
    )
    foreach ($hand in $hands) {
        $image = $hand.Image
        $image.Source = $peek
        $image.Width = $width
        $image.Height = $dragon.Height
        [Windows.Controls.Canvas]::SetTop($image,[Windows.Controls.Canvas]::GetTop($dragon))
        $image.Clip = [Windows.Media.EllipseGeometry]::new(
            [Windows.Point]::new(0.952*$width,$hand.Center*$image.Height),0.054*$width,0.036*$image.Height)
        [Windows.Controls.Canvas]::SetLeft($image,$dragonX)
        $handSlide = Add-PetSlide $image $direction
        $start = $hand.Start
        Start-PetSequence $handSlide $x @(0,(16*$direction*$peekScale),$start,(16*$direction*$peekScale),($start+48),(-2*$direction*$peekScale),($start+78),0)
        Start-PetSequence $image $opacity @(0,0,$start,0,($start+27),1,$hand.End,1,560,0)
    }
    Start-PetSequence $slide $x @(0,(150*$direction*$peekScale),337,(150*$direction*$peekScale),474,(-9*$direction*$peekScale),530,(3*$direction*$peekScale),585,0)
    Start-PetSequence $dragon $opacity @(0,0,337,0,380,1)
}

# Each pose has an independent transform so the mouse anchor is unaffected by the motion.
$poseScale = @{}
$poseTurn = @{}
foreach ($pose in @($sleepingPose,$heldPose)) {
    $group = [Windows.Media.TransformGroup]::new()
    $poseScale[$pose.Name] = [Windows.Media.ScaleTransform]::new(1,1)
    $poseTurn[$pose.Name] = [Windows.Media.RotateTransform]::new()
    $group.Children.Add($poseScale[$pose.Name])
    $group.Children.Add($poseTurn[$pose.Name])
    $pose.RenderTransform = $group
}
$poseOpacity = [Windows.UIElement]::OpacityProperty
$poseScaleY = [Windows.Media.ScaleTransform]::ScaleYProperty
$poseScaleX = [Windows.Media.ScaleTransform]::ScaleXProperty
$poseAngle = [Windows.Media.RotateTransform]::AngleProperty

function New-BlinkFrame($source, [double]$closedAmount) {
    $width = $source.PixelWidth
    $height = $source.PixelHeight
    $stride = 4*$width
    $original = [byte[]]::new($stride*$height)
    $source.CopyPixels($original,$stride,0)
    $pixels = [byte[]]$original.Clone()
    # The centers and radii are measured on the front-facing drawing.
    foreach ($eye in @(@(0.389,0.404),@(0.620,0.398))) {
        $centerX = $eye[0]*$width
        $centerY = $eye[1]*$height
        $radiusX = 0.082*$width
        $radiusY = 0.035*$height
        for ($x=[int]($centerX-$radiusX); $x -le [int]($centerX+$radiusX); $x++) {
            $falloff = [Math]::Max(0,1-[Math]::Pow(($x-$centerX)/$radiusX,4))
            $compression = 1-$closedAmount*$falloff
            for ($y=[int]($centerY-$radiusY); $y -le [int]($centerY+$radiusY); $y++) {
                $distance = ($y-$centerY)/$radiusY
                $mapped = $distance/($compression+(1-$compression)*[Math]::Abs($distance))
                $sampleY = $centerY+$radiusY*$mapped
                $fromY = [int][Math]::Floor($sampleY)
                $weight = $sampleY-$fromY
                $from = 4*($fromY*$width+$x)
                $to = 4*($y*$width+$x)
                for ($channel=0; $channel -lt 4; $channel++) {
                    $pixels[$to+$channel] = [byte]((1-$weight)*$original[$from+$channel]+$weight*$original[$from+$stride+$channel])
                }
            }
        }
    }
    $frame = [Windows.Media.Imaging.BitmapSource]::Create(
        $width,$height,96,96,[Windows.Media.PixelFormats]::Bgra32,$null,$pixels,$stride)
    $frame.Freeze()
    return $frame
}

function Read-WingLayer([string]$name) {
    $image = [Windows.Media.Imaging.BitmapImage]::new([uri](Join-Path $PSScriptRoot $name))
    $image.Freeze()
    return $image
}
$wingBase = Read-WingLayer 'standing-hair-base.png'
$leftWing = Read-WingLayer 'standing-wing-left.png'
$rightWing = Read-WingLayer 'standing-wing-right.png'

function New-WingFrame([double]$angle) {
    $width = $wingBase.PixelWidth
    $height = $wingBase.PixelHeight
    $bounds = [Windows.Rect]::new(0,0,$width,$height)
    $visual = [Windows.Media.DrawingVisual]::new()
    $paint = $visual.RenderOpen()
    $paint.DrawImage($wingBase,$bounds)
    $paint.PushTransform([Windows.Media.RotateTransform]::new($angle,0.373*$width,0.619*$height))
    $paint.DrawImage($leftWing,$bounds)
    $paint.Pop()
    $paint.PushTransform([Windows.Media.RotateTransform]::new(-$angle,0.652*$width,0.619*$height))
    $paint.DrawImage($rightWing,$bounds)
    $paint.Pop()
    $paint.Close()
    $image = [Windows.Media.Imaging.RenderTargetBitmap]::new(
        $width,$height,96,96,[Windows.Media.PixelFormats]::Pbgra32)
    $image.Render($visual)
    $frame = [Windows.Media.Imaging.FormatConvertedBitmap]::new(
        $image,[Windows.Media.PixelFormats]::Bgra32,$null,0)
    $frame.Freeze()
    return $frame
}
function Start-StandingBlink {
    if ($pet.Side -ne 'Free' -or $pet.Idle -or $pet.Drag -or !$window.IsVisible -or
        ![Windows.SystemParameters]::ClientAreaAnimation) { return }
    $pose = $pet.WingFrame
    $blinkHalf = New-BlinkFrame $pose 0.53
    $blinkClosed = New-BlinkFrame $pose 0.95
    $blink = [Windows.Media.Animation.ObjectAnimationUsingKeyFrames]::new()
    $blink.FillBehavior = 'Stop'
    foreach ($frame in @(@(0,$pet.WingFrame),@(45,$blinkHalf),@(85,$blinkClosed),
            @(145,$blinkHalf),@(200,$pet.WingFrame))) {
        $time = [Windows.Media.Animation.KeyTime]::FromTimeSpan([timespan]::FromMilliseconds($frame[0]))
        $blink.KeyFrames.Add([Windows.Media.Animation.DiscreteObjectKeyFrame]::new($frame[1],$time))
    }
    $dragon.BeginAnimation([Windows.Controls.Image]::SourceProperty,$blink)
}

function Start-PetTap {
    if ($pet.Side -ne 'Free' -or $pet.Idle -or ![Windows.SystemParameters]::ClientAreaAnimation) { return }
    $bodyScale = $dragon.RenderTransform.Children[0]
    Start-PetSequence $bodyScale $poseScaleY @(0,1,85,0.89,190,1.035,315,1)
    Start-StandingBlink
}

function Enter-PetSleep([switch]$Manual) {
    if ($pet.PreventSleep -and !$Manual) { return }
    $dragon.BeginAnimation([Windows.Controls.Image]::SourceProperty,$null)
    $pet.Idle = $true
    Update-BubbleVisibility
    $sleepingPose.IsHitTestVisible = $true
    Start-PetSequence $dragon $poseOpacity @(0,1,360,1,760,0)
    $frontSlide = $dragon.RenderTransform.Children[1]
    Start-PetSequence $frontSlide ([Windows.Media.TranslateTransform]::YProperty) @(0,0,220,7,360,0,760,13)
    Start-PetSequence $sleepingPose $poseOpacity @(0,0,430,0,840,1)
    Start-PetSequence $poseScale.SleepingPose $poseScaleX @(0,0.82,480,0.82,840,1)
    $breath = [Windows.Media.Animation.DoubleAnimation]::new(0.982,1.015,
        [Windows.Duration]::new([timespan]::FromMilliseconds(1150)))
    $breath.BeginTime = [timespan]::FromMilliseconds(840)
    $breath.AutoReverse = $true
    $breath.RepeatBehavior = [Windows.Media.Animation.RepeatBehavior]::Forever
    $poseScale.SleepingPose.BeginAnimation($poseScaleY,$breath)
}

function Touch-Pet {
    $pet.LastTouch = [datetime]::UtcNow
    if (!$pet.Idle) { return }
    $pet.Idle = $false
    $sleepingPose.IsHitTestVisible = $false
    Update-BubbleVisibility
    $sleepOpacity = $sleepingPose.Opacity
    $frontOpacity = $dragon.Opacity
    Start-PetSequence $sleepingPose $poseOpacity @(0,$sleepOpacity,130,$sleepOpacity,420,0)
    Start-PetSequence $poseScale.SleepingPose $poseScaleX @(0,1,160,1.07,420,1)
    Start-PetSequence $poseScale.SleepingPose $poseScaleY @(0,1,180,1.10,420,1)
    Start-PetSequence $dragon $poseOpacity @(0,$frontOpacity,180,$frontOpacity,420,1)
    $slide = $dragon.RenderTransform.Children[1]
    Start-PetSequence $slide ([Windows.Media.TranslateTransform]::YProperty) @(0,$slide.Y,420,0)
}

function Update-HeldPose([int]$mouseX) {
    if (!$pet.Held -and $pet.Side -eq 'Free') {
        $dragon.BeginAnimation([Windows.Controls.Image]::SourceProperty,$null)
        $pet.Held = $true
        $pet.LastMouseX = $mouseX
        $pet.LagClock = [datetime]::MinValue
        Start-PetSequence $sleepingPose $poseOpacity @(0,$sleepingPose.Opacity,100,0)
        Start-PetSequence $heldPose $poseOpacity @(0,0,145,1)
        Start-PetSequence $dragon $poseOpacity @(0,$dragon.Opacity,140,0)
        Start-PetSequence $poseScale.HeldPose $poseScaleY @(0,0.94,120,1.03,215,1)
    }
    if (!$pet.Held -or ([datetime]::UtcNow-$pet.LagClock).TotalMilliseconds -lt 32) { return }
    $lean = [Math]::Max(-11,[Math]::Min(11,($mouseX-$pet.LastMouseX)*0.55))
    $pet.LastMouseX = $mouseX
    $pet.LagClock = [datetime]::UtcNow
    $tilt = $poseTurn.HeldPose.Angle
    Start-PetSequence $poseTurn.HeldPose $poseAngle @(0,$tilt,105,$lean,300,0)
}

function End-HeldPose {
    if (!$pet.Held) { return }
    $pet.Held = $false
    if ($pet.Side -ne 'Free') { return }
    Start-PetSequence $heldPose $poseOpacity @(0,$heldPose.Opacity,90,0)
    Start-PetSequence $dragon $poseOpacity @(0,$dragon.Opacity,100,1)
    $landing = [Windows.Media.TranslateTransform]::new()
    $layers = $dragon.RenderTransform.Children
    if ($layers.Count -eq 3) { $layers.RemoveAt(2) }
    $layers.Add($landing)
    Start-PetSequence $landing ([Windows.Media.TranslateTransform]::YProperty) @(0,-4,95,7,170,-4,230,2,300,0)
    Start-PetSequence $landing ([Windows.Media.TranslateTransform]::XProperty) @(0,0,170,-2,220,2,270,0)
}

function Set-PetPositionInScene([double]$dragonX, [bool]$bubbleLeft) {
    [Windows.Controls.Canvas]::SetLeft($dragon,$dragonX)
    foreach ($pose in @($sleepingPose,$heldPose)) {
        $poseLeft = $dragonX + ($dragon.Width-$pose.Width)/2
        [Windows.Controls.Canvas]::SetLeft($pose,[Math]::Max(0,[Math]::Min($scene.Width-$pose.Width,$poseLeft)))
    }
    $bubbleX = 57
    $mirror = 1
    if ($bubbleLeft) {
        $bubbleX = 0
        $mirror = -1
    }
    [Windows.Controls.Canvas]::SetLeft($bubble,$bubbleX)
    $cloud.RenderTransformOrigin = [Windows.Point]::new(0.5,0.5)
    $cloud.RenderTransform = [Windows.Media.ScaleTransform]::new($mirror,1)
}

function Set-PetLayout([string]$side, [bool]$bubbleLeft, [bool]$transition = $false) {
    $oldSide = $pet.Side
    $pet.Side = $side
    $pet.BubbleLeft = $bubbleLeft
    $scale = $pet.Zoom / 100.0
    $bubbleOpacity = $cloud.Opacity
    $transition = $transition -and [Windows.SystemParameters]::ClientAreaAnimation -and ($oldSide -ne $side)

    $dragon.BeginAnimation([Windows.Controls.Image]::SourceProperty,$null)
    $dragon.Height = 229
    [Windows.Controls.Canvas]::SetTop($dragon,131)
    $dragon.Width = 166
    $pet.WingFrame = $front
    $dragon.Source = $front
    $dragonX = 0
    $dragonMirror = 1
    $bubbleTarget = Get-BubbleOpacity
    if ($side -ne 'Free') {
        $bubbleTarget = 0.0
        $dragon.Source = $peek
        $dragon.Height = 206.1
        [Windows.Controls.Canvas]::SetTop($dragon,360-$dragon.Height)
        $dragon.Width = $dragon.Height * $peek.PixelWidth / $peek.PixelHeight
        if ($side -eq 'Left') { $dragonMirror = -1 }
        if ($side -eq 'Right') { $dragonX = $scene.Width - $dragon.Width }
    } elseif ($bubbleLeft) {
        $dragonX = $scene.Width - $dragon.Width
    }

    $wall = $side
    if ($side -eq 'Free') { $wall = $oldSide }
    Set-PetPositionInScene $dragonX ($bubbleLeft -or $side -eq 'Right')
    if ($pet.MenuOpen) { $bubbleTarget = 1.0 }
    $cloud.IsHitTestVisible = $bubbleTarget -gt 0

    $slide = Add-PetSlide $dragon $dragonMirror

    $opacityProperty = [Windows.UIElement]::OpacityProperty
    $previousPose.Visibility = 'Collapsed'
    foreach ($effect in @($previousPose,$wind,$upperGrip,$lowerGrip)) {
        $effect.BeginAnimation($opacityProperty,$null)
        $effect.Opacity = 0
    }
    $dragon.BeginAnimation($opacityProperty,$null)
    $dragon.Opacity = 1
    if ($side -ne 'Free') {
        $pet.Held = $false
        $pet.Idle = $false
        foreach ($pose in @($sleepingPose,$heldPose)) {
            $pose.BeginAnimation($poseOpacity,$null)
            $pose.Opacity = 0
        }
    } elseif ($pet.Held) {
        $dragon.Opacity = 0
    } elseif ($pet.Idle) {
        $dragon.Opacity = 0
    }
    foreach ($element in @($cloud,$bubbleText)) {
        $element.BeginAnimation($opacityProperty,$null)
        $element.Opacity = $bubbleTarget
        if ($transition) { Start-PetAnimation $element $opacityProperty $bubbleOpacity $bubbleTarget }
    }
    if ($transition) {
        $direction = 1
        if ($wall -eq 'Left') { $direction = -1 }
        if ($side -eq 'Free') {
            Start-PetAnimation $slide ([Windows.Media.TranslateTransform]::XProperty) (12*$direction) 0
            Start-PetAnimation $dragon $opacityProperty 0.35 1
        } else {
            Start-DockSequence $direction $dragonX $slide ($oldSide -eq 'Free')
        }
    }
    $window.Width = $scene.Width * $scale
    $window.Height = $scene.Height * $scale
}

function Get-Placement {
    $origin = $window.PointToScreen([Windows.Point]::new(0,0))
    $device = [Windows.PresentationSource]::FromVisual($window).CompositionTarget.TransformToDevice
    return @{ X=$origin.X; Y=$origin.Y; DX=$device.M11; DY=$device.M22 }
}

function Move-Pet($placement, $area, [double]$dragonLeft, [double]$bottom, [string]$side) {
    $scale = $pet.Zoom / 100.0
    $unitX = $scale * $placement.DX
    $bubbleLeft = $pet.BubbleLeft
    if ($side -eq 'Free' -and !$pet.Drag.Moved) {
        $rightSpace = $area.Right - $dragonLeft
        $leftSpace = $dragonLeft + $dragon.Width*$unitX - $area.Left
        $required = $scene.Width*$unitX
        if ($pet.BubbleLeft) {
            $bubbleLeft = $rightSpace -lt $required + 24*$unitX -and $leftSpace -gt $rightSpace - 24*$unitX
        } else {
            $bubbleLeft = $rightSpace -lt $required -and $leftSpace -gt $rightSpace
        }
    } elseif ($side -eq 'Free' -and $pet.Side -ne 'Free') {
        $bubbleLeft = $pet.Side -eq 'Right'
    }
    if ($side -ne $pet.Side) {
        Set-PetLayout $side $bubbleLeft $true
    } else {
        if ($side -eq 'Free' -and $bubbleLeft -ne $pet.BubbleLeft) {
            $pet.BubbleLeft = $bubbleLeft
            $dragonX = 0
            if ($bubbleLeft) { $dragonX = $scene.Width - $dragon.Width }
            Set-PetPositionInScene $dragonX $bubbleLeft
        }
        $window.Width = $scene.Width * $scale
        $window.Height = $scene.Height * $scale
    }
    $width = $window.Width * $placement.DX
    $height = $window.Height * $placement.DY
    $left = $dragonLeft - [Windows.Controls.Canvas]::GetLeft($dragon)*$unitX
    if ($side -eq 'Right') { $left = $area.Right - $width }
    if ($side -eq 'Left') { $left = $area.Left }
    if ($side -eq 'Free') {
        if ($pet.Drag.Moved) {
            # The bubble is hidden while dragging. Keep only the character on screen.
            $offset = [Windows.Controls.Canvas]::GetLeft($dragon)*$unitX
            $left = [Math]::Max($area.Left-$offset,[Math]::Min($area.Right-$dragon.Width*$unitX-$offset,$left))
        } elseif ($width -le $area.Width) {
            $left = [Math]::Max($area.Left,[Math]::Min($area.Right-$width,$left))
        }
    }
    $top = [Math]::Max($area.Top,[Math]::Min($area.Bottom-$height,$bottom-$height))
    if ([Math]::Abs($left - $placement.X) -ge 1) { $window.Left += ($left - $placement.X) / $placement.DX }
    if ([Math]::Abs($top - $placement.Y) -ge 1) { $window.Top += ($top - $placement.Y) / $placement.DY }
}

function Get-DragDockSide($drag, $cursor, $area, [double]$left, [double]$unit) {
    if ($drag.DockSide -ne 'Free') {
        $direction = 1
        if ($drag.DockSide -eq 'Left') { $direction = -1 }
        $point = $cursor.X * $direction
        $drag.DockExtreme = [Math]::Max($drag.DockExtreme, $point)
        $pastMonitor = $area -ne $drag.DockArea -and
            ($cursor.X -lt $drag.DockArea.Left - 48*$unit -or $cursor.X -ge $drag.DockArea.Right + 48*$unit)
        if (!$pastMonitor -and ($drag.DockExtreme - $point) -lt 32*$unit) {
            return $drag.DockSide
        }
        $drag.DockSide = 'Free'
        # The event that pulls away breaks the latch before another edge can be captured.
        return 'Free'
    }

    if ($left -le $area.Left+16*$unit) {
        $drag.DockSide = 'Left'
        $drag.DockExtreme = -$cursor.X
    } elseif ($left + 166*$unit -ge $area.Right-16*$unit) {
        $drag.DockSide = 'Right'
        $drag.DockExtreme = $cursor.X
    }
    if ($drag.DockSide -ne 'Free') { $drag.DockArea = $area }
    return $drag.DockSide
}

function Set-Zoom([int]$percent) {
    if ($percent -eq $pet.Zoom) { return }
    $placement = Get-Placement
    $area = [Windows.Forms.Screen]::FromHandle(([Windows.Interop.WindowInteropHelper]::new($window)).Handle).WorkingArea
    $bottom = $placement.Y + $window.Height*$placement.DY
    $center = $placement.X + ([Windows.Controls.Canvas]::GetLeft($dragon)+$dragon.Width/2)*($pet.Zoom/100.0)*$placement.DX
    $pet.Zoom = $percent
    $dragonLeft = $center - 83*($percent/100.0)*$placement.DX
    Move-Pet $placement $area $dragonLeft $bottom $pet.Side
    $zoomSlider.Value = $pet.Zoom
}

function Get-BubbleOpacity {
    return [double]($pet.MenuOpen -or ($pet.Side -eq 'Free' -and !$pet.Idle -and !$pet.Drag.Moved))
}

function Update-BubbleVisibility {
    $target = Get-BubbleOpacity
    foreach ($element in @($cloud,$bubbleText)) {
        $element.BeginAnimation([Windows.UIElement]::OpacityProperty,$null)
        $element.Opacity = $target
    }
    $cloud.IsHitTestVisible = $target -gt 0
}

function Set-BubbleMenu([bool]$open) {
    $pet.MenuOpen = $open
    $bubbleMenu.Visibility = 'Collapsed'
    $bubbleText.Visibility = 'Visible'
    if ($open) {
        $bubbleMenu.Visibility = 'Visible'
        $bubbleText.Visibility = 'Collapsed'
        $zoomSlider.Value = $pet.Zoom
    }
    Update-BubbleVisibility
}

function Update-Bubble {
    $data = Get-Metrics
    if ($data.Round) {
        $r = $data.Round
        $totalLabel.Text = 'Codex 上轮 · {0:N0} Token' -f ($r.Input+$r.Output)
        $detail.Text = '输入 {0:N0}（缓存 {1:N0}） · 输出 {2:N0}' -f $r.Input,$r.Cached,$r.Output
    } else {
        $totalLabel.Text = '等待 Codex 完成一轮'
        $detail.Text = '普通 ChatGPT 逐轮用量不可读'
    }
    $meter.Visibility = 'Collapsed'
    $reset.Text = ''
    if (!$data.Quota) {
        $quotaLabel.Text = '五小时额度 · 暂无数据'
    } elseif ($data.Quota.Reset -and [datetimeoffset]::FromUnixTimeSeconds($data.Quota.Reset) -le [datetimeoffset]::Now) {
        $quotaLabel.Text = '五小时额度 · 等待新快照'
    } else {
        $q = $data.Quota
        $meter.Visibility = 'Visible'
        $meter.Value = [Math]::Min(100,[Math]::Max(0,100-$q.Used))
        $quotaLabel.Text = '五小时剩余 {0:0.#}%' -f $meter.Value
        if ($q.Reset) {
            $reset.Text = '{0:MM-dd HH:mm} 重置 · {1:HH:mm} 读数' -f
                [datetimeoffset]::FromUnixTimeSeconds($q.Reset).ToLocalTime(),
                $q.Time.ToLocalTime()
        }
    }
}
$zoomSlider.Add_ValueChanged({
    $zoomValue.Text = '{0:0}%' -f $zoomSlider.Value
    if (!$pet.AdjustingZoom -and $window.IsLoaded) { Set-Zoom ([int]$zoomSlider.Value) }
})
$zoomSlider.Add_PreviewMouseLeftButtonDown({ $pet.AdjustingZoom = $true })
$zoomSlider.Add_PreviewMouseLeftButtonUp({
    $pet.AdjustingZoom = $false
    Set-Zoom ([int]$zoomSlider.Value)
})
$zoomSlider.Add_LostMouseCapture({
    if ($pet.AdjustingZoom) {
        $pet.AdjustingZoom = $false
        Set-Zoom ([int]$zoomSlider.Value)
    }
})
$window.FindName('RefreshUsage').Add_Click({ Update-Bubble; Set-BubbleMenu $false })
$window.FindName('OpenUsage').Add_Click({ Start-Process 'https://chatgpt.com/#settings/usage' })
$window.FindName('CloseMenu').Add_Click({ Set-BubbleMenu $false })
$window.FindName('ClosePet').Add_Click({ $window.Close() })
$pet.Zoom = $PreviewScale
$zoomSlider.Value = $pet.Zoom
$zoomValue.Text = '{0:0}%' -f $pet.Zoom
Set-PetLayout $PreviewSide $false
if ($PreviewMenu) { Set-BubbleMenu $true }
Update-Bubble
if ($PreviewPath) {
    $content = $window.Content
    $size = [Windows.Size]::new($window.Width,$window.Height)
    $content.Measure($size)
    $content.Arrange([Windows.Rect]::new($size))
    $content.UpdateLayout()
    $preview = [Windows.Media.Imaging.RenderTargetBitmap]::new(
        [int]$size.Width,[int]$size.Height,96,96,[Windows.Media.PixelFormats]::Pbgra32)
    $preview.Render($content)
    $encoder = [Windows.Media.Imaging.PngBitmapEncoder]::new()
    $encoder.Frames.Add([Windows.Media.Imaging.BitmapFrame]::Create($preview))
    $imageFile = [IO.File]::Create($PreviewPath)
    try { $encoder.Save($imageFile) } finally { $imageFile.Dispose() }
}
if ($Check -or $PreviewPath) {
    Write-Output $totalLabel.Text, $detail.Text, $quotaLabel.Text, $reset.Text
    return
}

$app = [Windows.Application]::new()
$app.ShutdownMode = 'OnExplicitShutdown'
$trayIcon = [Drawing.Icon]::new((Join-Path $PSScriptRoot 'dragon-tray.ico'))
$tray = [Windows.Forms.NotifyIcon]::new()
$tray.Icon = $trayIcon
$tray.Text = 'ChatGPT 桌宠'
$trayMenu = [Windows.Forms.ContextMenuStrip]::new()
$restorePet = $trayMenu.Items.Add('恢复桌宠')
$exitPet = $trayMenu.Items.Add('退出')
$tray.ContextMenuStrip = $trayMenu

function Hide-DesktopPet {
    Set-BubbleMenu $false
    $tray.Visible = $true
    $window.Hide()
}

function Show-DesktopPet {
    $window.Show()
    [void]$window.Activate()
    $tray.Visible = $false
    Touch-Pet
}

$window.FindName('PreventSleep').Add_Checked({
    $pet.PreventSleep = $true
    Touch-Pet
})
$window.FindName('PreventSleep').Add_Unchecked({
    $pet.PreventSleep = $false
    Touch-Pet
})
$window.FindName('SleepNow').Add_Click({
    Set-BubbleMenu $false
    if ($pet.Side -ne 'Free') {
        $position = Get-Placement
        $area = [Windows.Forms.Screen]::FromHandle(([Windows.Interop.WindowInteropHelper]::new($window)).Handle).WorkingArea
        $unit = ($pet.Zoom/100.0)*$position.DX
        $rightSide = $pet.Side -eq 'Right'
        $left = $area.Left + 8*$unit
        if ($rightSide) { $left = $area.Right - 174*$unit }
        Set-PetLayout 'Free' $rightSide
        Move-Pet $position $area $left ($position.Y+$window.Height*$position.DY) 'Free'
    }
    Enter-PetSleep -Manual
})
$window.FindName('HidePet').Add_Click({ Hide-DesktopPet })
$tray.Add_MouseClick({ if ($_.Button -eq 'Left') { Show-DesktopPet } })
$restorePet.Add_Click({ Show-DesktopPet })
$exitPet.Add_Click({ $window.Close() })

$dragon.ToolTip = '拖动移动 · 滚轮缩放 · 右键打开气泡菜单'
$window.Add_PreviewMouseRightButtonUp({
    Touch-Pet
    if (!$pet.Drag) { Set-BubbleMenu (!$pet.MenuOpen) }
    $_.Handled = $true
})
$window.Add_PreviewMouseWheel({
    if ($pet.Drag -or $_.Delta -eq 0) { return }
    Touch-Pet
    Set-Zoom ([Math]::Max(60,[Math]::Min(150,$pet.Zoom + 5*[Math]::Sign($_.Delta))))
    $_.Handled = $true
})
$window.Add_MouseLeftButtonDown({
    if ($pet.MenuOpen -and $bubbleMenu.IsMouseOver) { return }
    $tapStanding = !$pet.Idle
    Touch-Pet
    if ($pet.MenuOpen) { Set-BubbleMenu $false }
    $position = Get-Placement
    $cursor = [Windows.Forms.Cursor]::Position
    $area = [Windows.Forms.Screen]::FromPoint($cursor).WorkingArea
    $scale = $pet.Zoom / 100.0
    $left = $position.X + [Windows.Controls.Canvas]::GetLeft($dragon)*$scale*$position.DX
    if ($pet.Side -eq 'Right') { $left = $area.Right - 166*$scale*$position.DX }
    if ($pet.Side -eq 'Left') { $left = $area.Left }
    $edge = $cursor.X
    if ($pet.Side -eq 'Left') { $edge = -$cursor.X }
    $pet.Drag = @{
        Cursor=$cursor; LastCursor=$cursor; X=$left
        Bottom=$position.Y+$window.Height*$position.DY; Moved=$false; TapStanding=$tapStanding
        DockSide=$pet.Side; DockArea=$area; DockExtreme=$edge
    }
    [void]$window.CaptureMouse()
})
$window.Add_MouseMove({
    if (!$pet.Drag -or $_.LeftButton -ne 'Pressed') { return }
    $drag = $pet.Drag
    $cursor = [Windows.Forms.Cursor]::Position
    if ($cursor -eq $drag.LastCursor) { return }
    $drag.LastCursor = $cursor
    $dx = $cursor.X - $drag.Cursor.X
    $dy = $cursor.Y - $drag.Cursor.Y
    if (!$drag.Moved) {
        if ([Math]::Abs($dx)+[Math]::Abs($dy) -lt 5) { return }
        $drag.Moved = $true
        Update-BubbleVisibility
    }

    $position = Get-Placement
    $area = [Windows.Forms.Screen]::FromPoint($cursor).WorkingArea
    $left = $drag.X + $dx
    $unit = ($pet.Zoom/100.0)*$position.DX
    $oldSide = $drag.DockSide
    $side = Get-DragDockSide $drag $cursor $area $left $unit
    if ($side -ne 'Free') {
        $area = $drag.DockArea
    } elseif ($oldSide -ne 'Free') {
        $left = $area.Left + 35*$unit
        if ($oldSide -eq 'Right') { $left = $area.Right - (166+35)*$unit }
        if ($cursor.X -gt $area.Left + 35*$unit -and $cursor.X -lt $area.Right - 35*$unit) {
            $left = [Math]::Max($area.Left + 35*$unit,[Math]::Min($area.Right-(166+35)*$unit,$drag.X+$dx))
        }
        $drag.X = $left - $dx
    }
    $pet.LastTouch = [datetime]::UtcNow
    Move-Pet $position $area $left ($drag.Bottom+$dy) $side
    if ($side -eq 'Free' -and [Windows.SystemParameters]::ClientAreaAnimation) { Update-HeldPose $cursor.X }
})
$window.Add_MouseLeftButtonUp({
    if (!$pet.Drag -or !$window.IsMouseCaptured) { return }
    $tap = !$pet.Drag.Moved -and $pet.Drag.TapStanding
    $window.ReleaseMouseCapture()
    if ($tap) { Start-PetTap }
})
$window.Add_LostMouseCapture({
    if (!$pet.Drag -or $_.OriginalSource -ne $window) { return }
    $moved = $pet.Drag.Moved
    $pet.Drag = $null
    if ($moved -and $pet.Side -eq 'Free') {
        $position = Get-Placement
        $unit = ($pet.Zoom/100.0)*$position.DX
        $dragonLeft = $position.X + [Windows.Controls.Canvas]::GetLeft($dragon)*$unit
        $center = [Drawing.Point]::new([int]($dragonLeft+$dragon.Width*$unit/2),
            [int]($position.Y+$window.Height*$position.DY/2))
        $area = [Windows.Forms.Screen]::FromPoint($center).WorkingArea
        Move-Pet $position $area $dragonLeft ($position.Y+$window.Height*$position.DY) 'Free'
    }
    End-HeldPose
    Update-BubbleVisibility
})
$window.Add_PreviewKeyDown({
    if ($_.Key -ne 'Escape') { return }
    if ($pet.MenuOpen) { Set-BubbleMenu $false } else { $window.Close() }
    $_.Handled = $true
})
$bounds = [Windows.SystemParameters]::WorkArea
$window.Left = [Math]::Max($bounds.Left, $bounds.Right - $window.Width - 24)
$window.Top = [Math]::Max($bounds.Top, $bounds.Bottom - $window.Height - 24)
Set-PetLayout 'Free' $true
$timer = [Windows.Threading.DispatcherTimer]::new()
$timer.Interval = [timespan]::FromSeconds(5)
$timer.Add_Tick({
    Update-Bubble
    if (!$pet.Idle -and !$pet.Drag -and !$pet.MenuOpen -and !$pet.PreventSleep -and $pet.Side -eq 'Free' -and
        ([datetime]::UtcNow-$pet.LastTouch).TotalMinutes -ge 2) {
        Enter-PetSleep
    }
})
$wingFrames = @{}
$wingClock = [Diagnostics.Stopwatch]::StartNew()
$wingTimer = [Windows.Threading.DispatcherTimer]::new()
$wingTimer.Interval = [timespan]::FromMilliseconds(110)
$wingTimer.Add_Tick({
    if (!$window.IsVisible -or $pet.Side -ne 'Free' -or $pet.Drag -or $pet.Idle -or
        ![Windows.SystemParameters]::ClientAreaAnimation) { return }
    $phase = [int][Math]::Round(5*[Math]::Sin($wingClock.Elapsed.TotalSeconds*2*[Math]::PI/3.4))
    if (!$wingFrames.ContainsKey($phase)) {
        $wingFrames[$phase] = New-WingFrame (0.72*$phase)
    }
    $pet.WingFrame = $wingFrames[$phase]
    $dragon.Source = $pet.WingFrame
})
$wingTimer.Start()
$blinkTimer = [Windows.Threading.DispatcherTimer]::new()
$blinkTimer.Interval = [timespan]::FromSeconds(4)
$blinkTimer.Add_Tick({
    $blinkTimer.Interval = [timespan]::FromMilliseconds((Get-Random -Minimum 3600 -Maximum 7900))
    Start-StandingBlink
})
$blinkTimer.Start()
$window.Add_Closed({
    $timer.Stop()
    $blinkTimer.Stop()
    $wingTimer.Stop()
    $tray.Visible = $false
    $tray.Dispose()
    $trayMenu.Dispose()
    $trayIcon.Dispose()
    $app.Shutdown()
})
$timer.Start()
[void]$app.Run($window)


