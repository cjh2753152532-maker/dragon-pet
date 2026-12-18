param([string]$PreviewPath)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName PresentationCore, WindowsBase
$project = Split-Path $PSScriptRoot
$inputs = Join-Path $PSScriptRoot "source"
New-Item -ItemType Directory -Force $inputs | Out-Null
Copy-Item (Join-Path $project "standing-wing-*.png") $inputs
$source = Get-Content -LiteralPath (Join-Path $project 'pet.ps1') -Raw -Encoding UTF8
$start = $source.IndexOf('function Import-Cutout')
$end = $source.IndexOf('$codexHome',$start)
. ([scriptblock]::Create($source.Substring($start,$end-$start).Replace('(Join-Path $PSScriptRoot $file)','$file')))

$renderer = @'
using System;
using System.Collections.Generic;

public static class PoseRenderer {
    public sealed class Part {
        public readonly double X,Y,Rx,Ry,Dx,Dy,Phase,Turn;
        public Part(double x,double y,double rx,double ry,double dx,double dy,double phase,double turn) {
            X=x;Y=y;Rx=rx;Ry=ry;Dx=dx;Dy=dy;Phase=phase;Turn=turn;
        }
    }

    public sealed class TailHinge {
        public readonly double RootX,RootY,TipX,TipY,Band,Angle,Phase;
        public TailHinge(double rx,double ry,double tx,double ty,double band,double angle,double phase) {
            RootX=rx;RootY=ry;TipX=tx;TipY=ty;Band=band;Angle=angle;Phase=phase;
        }
    }

    private static double Smooth(double start,double end,double value) {
        double t=Math.Max(0,Math.Min(1,(value-start)/(end-start)));
        return t*t*(3-2*t);
    }

    public static byte[] Frame(byte[] pixels,int width,int height,Part[] parts, TailHinge tail, double phase,bool blink) {
        byte[] output = new byte[pixels.Length];
        var waves = new double[parts.Length];
        for(int p=0;p<parts.Length;p++) waves[p]=Math.Sin(phase+parts[p].Phase);
        double rootX=0,rootY=0,axisX=0,axisY=0,length=0,band=0,angle=0;
        if(tail!=null) {
            rootX=tail.RootX*width; rootY=tail.RootY*height;
            axisX=tail.TipX*width-rootX; axisY=tail.TipY*height-rootY;
            length=Math.Sqrt(axisX*axisX+axisY*axisY);
            axisX/=length; axisY/=length;
            band=tail.Band*width;
            angle=tail.Angle*Math.PI/180*Math.Sin(phase+tail.Phase);
        }
        double wink = blink ? Math.Max(0, 1-Math.Abs(phase-5.1)/0.36) : 0;
        for (int y=0;y<height;y++) {
            double v=y/(double)height;
            for (int x=0;x<width;x++) {
                double u=x/(double)width, dx=0,dy=0;
                for(int p=0;p<parts.Length;p++) {
                    Part part=parts[p];
                    double hx=(u-part.X)/part.Rx, hy=(v-part.Y)/part.Ry;
                    double edge=1-hx*hx-hy*hy;
                    if(edge<=0) continue;
                    double amount=edge*edge*waves[p];
                    dx+=amount*(part.Dx-part.Turn*hy);
                    dy+=amount*(part.Dy+part.Turn*hx);
                }
                if(wink>0) {
                    double ex=Math.Min(Math.Abs(u-.389),Math.Abs(u-.620))/.082;
                    double ey=(v-(u<.5 ? .404 : .398))/.037;
                    if(ex<1 && Math.Abs(ey)<1) {
                        double squeeze=1-.86*wink*(1-ex*ex);
                        dy+=(ey/(squeeze+(1-squeeze)*Math.Abs(ey))-ey)*.037*height;
                    }
                }
                if(tail!=null) {
                    double px=x-rootX, py=y-rootY;
                    double along=(px*axisX+py*axisY)/length;
                    double across=Math.Abs(px*axisY-py*axisX);
                    double blend=Smooth(.12,.60,along)*(1-Smooth(1.17,1.48,along))
                        *(1-Smooth(band,band+11,across));
                    if(blend>0) {
                        // The free end turns as one piece. The blend is limited to its root and the surrounding space.
                        double a=angle*blend, c=Math.Cos(a), s=Math.Sin(a);
                        dx+=px*c-py*s-px;
                        dy+=px*s+py*c-py;
                    }
                }
                Sample(pixels,output,width,height,x,y,dx,dy);
            }
        }
        return output;
    }

    private static void Sample(byte[] pixels,byte[] output,int width,int height,int x,int y,double dx,double dy) {
        int destination=4*(y*width+x);
        if(dx==0 && dy==0) {
            Buffer.BlockCopy(pixels,destination,output,destination,4);
            return;
        }
        double sx=Math.Max(0,Math.Min(width-1,x+dx));
        double sy=Math.Max(0,Math.Min(height-1,y+dy));
        int x0=(int)sx,y0=(int)sy;
        int a=4*(y0*width+x0), b=x0+1<width ? a+4 : a;
        int line=y0+1<height ? width*4 : 0;
        double fx=sx-x0,fy=sy-y0;
        for(int c=0;c<4;c++) {
            double top=(1-fx)*pixels[a+c]+fx*pixels[b+c];
            double bottom=(1-fx)*pixels[a+line+c]+fx*pixels[b+line+c];
            output[destination+c]=(byte)Math.Round((1-fy)*top+fy*bottom);
        }
    }
}
'@
Add-Type -TypeDefinition $renderer

function Save-Png($bitmap,[string]$path) {
    $encoder=[Windows.Media.Imaging.PngBitmapEncoder]::new()
    $encoder.Frames.Add([Windows.Media.Imaging.BitmapFrame]::Create($bitmap))
    $file=[IO.File]::Create($path)
    try { $encoder.Save($file) } finally { $file.Dispose() }
}
function Make-Atlas([string]$name,$bitmap,[double[][]]$regions,[int]$count,[bool]$blink,[double[]]$hinge) {
    $width=$bitmap.PixelWidth
    $height=$bitmap.PixelHeight
    $scale=320.0/$width
    $bitmap=[Windows.Media.Imaging.TransformedBitmap]::new($bitmap,[Windows.Media.ScaleTransform]::new($scale,$scale))
    $pixels=[Windows.Media.Imaging.FormatConvertedBitmap]::new($bitmap,[Windows.Media.PixelFormats]::Pbgra32,$null,0)
    $width=$pixels.PixelWidth
    $height=$pixels.PixelHeight
    $stride=$width*4
    $bytes=[byte[]]::new($stride*$height)
    $pixels.CopyPixels($bytes,$stride,0)
    $parts=@(foreach($region in $regions){
        [PoseRenderer+Part]::new($region[0],$region[1],$region[2],$region[3],$region[4],$region[5],$region[6],$region[7])
    })
    $tail=$null
    if ($hinge) {
        $tail=[PoseRenderer+TailHinge]::new($hinge[0],$hinge[1],$hinge[2],$hinge[3],$hinge[4],$hinge[5],$hinge[6])
    }
    $rows=[int][Math]::Ceiling($count/8.0)
    $atlas=[Windows.Media.Imaging.WriteableBitmap]::new($width*8,$height*$rows,96,96,[Windows.Media.PixelFormats]::Pbgra32,$null)
    for($i=0;$i -lt $count;$i++) {
        $frame=[PoseRenderer]::Frame($bytes,$width,$height,$parts,$tail,2*[Math]::PI*$i/$count,$blink)
        $rect=[Windows.Int32Rect]::new($width*($i%8),$height*[Math]::Floor($i/8),$width,$height)
        $atlas.WritePixels($rect,$frame,$stride,0)
    }
    Save-Png $atlas (Join-Path $inputs $name)
    [pscustomobject]@{ Image=$atlas; Width=$width; Height=$height; Frames=$count }
}

$standing=[Windows.Media.Imaging.BitmapImage]::new([uri](Join-Path $project 'standing-hair-base.png'))
$held=Import-Cutout (Join-Path $project 'held-reference.png') @(0.187,0.084,0.559,0.897)
$sleep=Import-Cutout (Join-Path $project 'sleep-reference.png') @(0.039,0.095,0.895,0.794)
$peek=Import-Cutout (Join-Path $project 'peek-reference.png') @(0.211,0,0.571,1) -GreenScreen
# Hair and clothing are animated in DragonPet.jsx, not baked into the base layer.
$rest=Make-Atlas 'motion-standing.png' $standing @() 40 $true @(0.29,0.885,0.072,0.786,0.14,4.6,0.7)
$lift=Make-Atlas 'motion-held.png' $held @() 24 $false @(0.69,0.822,0.59,0.968,0.095,4.2,2.8)
$nap=Make-Atlas 'motion-sleep.png' $sleep @() 32 $false
$edge=Make-Atlas 'motion-peek.png' $peek @() 32 $false @(0.48,0.894,0.23,0.803,0.135,3.7,2.7)

if ($PreviewPath) {
    $sheet=[Windows.Media.DrawingVisual]::new()
    $draw=$sheet.RenderOpen()
    $draw.DrawRectangle([Windows.Media.Brushes]::White,$null,[Windows.Rect]::new(0,0,800,505))
    $i=0
    foreach ($pose in @($rest,$lift,$nap,$edge)) {
        foreach ($frame in @(1,5,10,13)) {
            $crop=[Windows.Int32Rect]::new(($frame%8)*$pose.Width,[Math]::Floor($frame/8)*$pose.Height,$pose.Width,$pose.Height)
            $bmp=[Windows.Media.Imaging.CroppedBitmap]::new($pose.Image,$crop)
            $w=110.0*$pose.Width/$pose.Height
            $draw.DrawImage($bmp,[Windows.Rect]::new(200*($i%4)+(200-$w)/2,126*[Math]::Floor($i/4),$w,110))
            $i++
        }
    }
    $draw.Close()
    $result=[Windows.Media.Imaging.RenderTargetBitmap]::new(800,505,96,96,[Windows.Media.PixelFormats]::Pbgra32)
    $result.Render($sheet)
    Save-Png $result $PreviewPath
}
