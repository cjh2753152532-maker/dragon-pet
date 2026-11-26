param([string]$PreviewPath)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName PresentationCore, WindowsBase
$project = Split-Path $PSScriptRoot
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
    Save-Png $atlas (Join-Path $project $name)
    [pscustomobject]@{ Image=$atlas; Width=$width; Height=$height; Frames=$count }
}

$standing=[Windows.Media.Imaging.BitmapImage]::new([uri](Join-Path $project 'standing-hair-base.png'))
$held=Import-Cutout (Join-Path $project 'held-reference.png') @(0.187,0.084,0.559,0.897)
$sleep=Import-Cutout (Join-Path $project 'sleep-reference.png') @(0.039,0.095,0.895,0.794)
$peek=Import-Cutout (Join-Path $project 'peek-reference.png') @(0.211,0,0.571,1) -GreenScreen
# Center X/Y, radii X/Y, lateral and vertical travel, phase offset, and twist.
$rest=Make-Atlas 'motion-standing.png' $standing @(
    @(0.55,0.10,0.14,0.14,2.7,0.9,0.6,1.7), # forelock
    @(0.18,0.57,0.16,0.19,3.9,1.5,0.2,2.1), # upper left hair
    @(0.86,0.57,0.14,0.19,3.6,1.6,2.3,-2.1), # upper right hair
    @(0.16,0.70,0.16,0.10,4.2,1.7,1.0,2.0), # left hair tips
    @(0.85,0.70,0.14,0.10,3.4,1.4,2.9,-1.9), # right hair tips
    @(0.775,0.427,0.078,0.087,2.1,0.8,1.8,1.5), # flower tassel
    @(0.541,0.471,0.031,0.047,0.7,1.3,2.4,0.3), # mouth/drool
    @(0.50,0.69,0.19,0.14,0.6,1.65,0,0.25), # chest breathing
    @(0.32,0.715,0.10,0.093,2.0,0.6,1.1,0.7), # left sleeve
    @(0.73,0.713,0.10,0.092,2.0,0.7,3.3,-0.8), # right sleeve
    @(0.59,0.83,0.12,0.12,1.6,0.8,2.7,0.6), # hanging ornaments
    @(0.27,0.915,0.17,0.08,2.1,1.1,0.3,0.8), # left hem
    @(0.76,0.92,0.18,0.069,2.3,1.2,2.0,1.1)  # right hem
) 32 $true @(0.29,0.885,0.072,0.786,0.14,4.6,0.7)
$lift=Make-Atlas 'motion-held.png' $held @(
    @(0.32,0.21,0.21,0.13,1.9,0.7,0.5,0.9),
    @(0.20,0.57,0.20,0.14,4.0,1.2,0.3,1.4),
    @(0.82,0.55,0.18,0.18,4.0,1.0,2.1,-1.8),
    @(0.41,0.65,0.11,0.16,2.7,1.7,1.1,1.2),
    @(0.59,0.65,0.11,0.16,2.5,1.7,2.4,1.0),
    @(0.53,0.86,0.25,0.09,2.4,1.3,2.1,0.9)
) 16 $false @(0.69,0.822,0.59,0.968,0.095,4.2,2.8)
$nap=Make-Atlas 'motion-sleep.png' $sleep @(
    @(0.30,0.25,0.17,0.16,0.8,1.3,0.2,0.5),
    @(0.76,0.57,0.22,0.18,1.3,2.8,0.8,1.0),
    @(0.58,0.76,0.25,0.17,0.9,2.1,0.25,0.4),
    @(0.078,0.26,0.08,0.14,1.0,2.6,2.2,0.3)
) 16 $false
$edge=Make-Atlas 'motion-peek.png' $peek @(
    @(0.49,0.14,0.16,0.15,2.1,0.7,0.4,1.1),
    @(0.30,0.55,0.17,0.16,2.3,1.3,1.4,-0.9),
    @(0.40,0.78,0.19,0.16,2.7,1.0,1.9,0.8)
) 16 $false @(0.48,0.894,0.23,0.803,0.135,3.7,2.7)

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

