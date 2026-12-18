(function(){
var dir=File($.fileName).parent.fsName+"/";
function log(msg){var f=File(dir+"build.log");if(f.open("a")){f.writeln(msg);f.close();}}
function importPNG(name){var it=app.project.importFile(new ImportOptions(File(dir+"source/"+name+".png")));it.mainSource.alphaMode=AlphaMode.STRAIGHT;return it;}
function tr(l,n){return l.property("ADBE Transform Group").property("ADBE "+n);}
function pos(l,x,y){tr(l,"Position").setValue([x,y]);}
function path(v){var s=new Shape();s.vertices=v;s.closed=true;var a=[];for(var i=0;i<v.length;i++)a.push([0,0]);s.inTangents=a;s.outTangents=a;return s;}
function art(c,name,v,col,line){
var l=c.layers.addShape();l.name=name;var g=l.property("ADBE Root Vectors Group");
g.addProperty("ADBE Vector Shape - Group").property("ADBE Vector Shape").setValue(path(v));
var fill=g.addProperty("ADBE Vector Graphic - Fill");fill.property("ADBE Vector Fill Color").setValue(col);
if(line){var st=g.addProperty("ADBE Vector Graphic - Stroke");st.property("ADBE Vector Stroke Color").setValue(line);st.property("ADBE Vector Stroke Width").setValue(1.9);st.property("ADBE Vector Stroke Line Join").setValue(2);}
return l;}
function mask(l,v){var m=l.property("ADBE Mask Parade").addProperty("ADBE Mask Atom");m.maskMode=MaskMode.SUBTRACT;m.property("ADBE Mask Shape").setValue(path(v));}
function anim(c,l,fn,n){for(var i=0;i<=n;i++){var f=fn(i/n),t=c.duration*i/n;tr(l,"Position").setValueAtTime(t,[f[0],f[1]]);tr(l,"Scale").setValueAtTime(t,[f[2],f[2]]);tr(l,"Opacity").setValueAtTime(t,f[3]);tr(l,"Rotate Z").setValueAtTime(t,f[4]);}}
function shine(c,x,y,size,delay,n){
var l=art(c,"Opal glint",[[0,-10],[2,-2],[8,0],[2,2],[0,10],[-2,2],[-8,0],[-2,-2]],[1,1,1],[0.73,0.55,0.87]);
anim(c,l,function(u){var t=(u+1-delay)%1,k=t<0.24?Math.pow(Math.sin(t/0.24*Math.PI),2):0;return [x+3*t,y-9*t,size*k,98*k,65*t-9];},n);
}
function blush(c,x,y,r,d,n){
var l=c.layers.addShape();l.name="Rose tint";var g=l.property("ADBE Root Vectors Group");
g.addProperty("ADBE Vector Shape - Ellipse").property("ADBE Vector Ellipse Size").setValue([r,9]);
g.addProperty("ADBE Vector Graphic - Fill").property("ADBE Vector Fill Color").setValue([1,.39,.54]);
var b=l.property("ADBE Effect Parade").addProperty("ADBE Gaussian Blur 2");b.property(1).setValue(6);
anim(c,l,function(t){var a=Math.sin(t*6.283185);return [x,y,100+10*a,17+10*a,d];},n);}
function rig(c,l,name,n){
var w=c.width,h=c.height;
var ctl=app.project.items.addComp(name+" - isolated motion",w,h,1,c.duration,c.frameRate);
var neutral=ctl.layers.addSolid([.5,.5,.5],"Fixed pixels",w,h,1);
function field(label,v,soft,x,y,lag){
var a=neutral.duplicate();a.name=label;a.moveToBeginning();
var m=a.property("ADBE Mask Parade").addProperty("ADBE Mask Atom");m.property("ADBE Mask Shape").setValue(path(v));m.property("ADBE Mask Feather").setValue([soft,soft]);
if(!x&&!y)return;
var fx=a.property("ADBE Effect Parade").addProperty("ADBE Fill");
var color=fx.property("ADBE Fill-0002");
for(var i=0;i<=n;i++){var u=i*2*Math.PI/n-lag;
var wave=.80*Math.sin(u)+.20*Math.sin(2*u+.65);
color.setValueAtTime(i/ctl.frameRate,[.5+x*wave/24,.5+y*Math.cos(u-.4)/24,.5,1]);}
}
if(name=="standing"){
field("Crown curl",[[127,-12],[206,-12],[202,29],[164,39],[140,32]],14,4.6,.35,.45);
field("Left temple flick",[[20,134],[61,137],[68,157],[57,190],[21,194]],10,.45,4.8,.76);
field("Right temple flick",[[280,137],[330,137],[330,192],[289,186],[280,171]],10,.65,-4.5,1.1);
field("Left outer lock",[[23,194],[81,206],[92,258],[71,282],[8,277]],19,4.8,1.8,.28);
field("Right outer lock",[[266,197],[317,199],[328,287],[268,281],[247,237]],18,4.6,-1.4,.81);
field("Left loose ends",[[-12,263],[62,254],[79,309],[64,329],[26,336],[-12,306]],12,6.6,1.55,1.12);
field("Right loose ends",[[263,259],[323,249],[330,334],[274,344],[257,313]],13,5.6,-1.8,1.58);
field("Left cheek lock",[[90,210],[123,214],[128,242],[103,261],[82,250]],10,3.4,.65,1.88);
field("Right cheek lock",[[209,217],[232,211],[246,249],[213,262],[200,243]],11,3.2,-.5,2.11);
field("Tassel",[[237,170],[256,171],[261,210],[233,210]],9,2.5,.35,1.9);
field("Breath",[[144,231],[189,231],[196,271],[146,273]],16,.1,1.25,.38);
field("Belt chains",[[165,314],[204,314],[213,366],[171,359]],14,1.8,.25,1.29);
field("Lock hands and shoulders",[[75,299],[106,267],[134,235],[148,289],[134,313],[81,337]],5,0,0);
field("Lock right sleeve",[[190,255],[206,248],[253,299],[254,323],[216,323]],5,0,0);
field("Keep face",[[78,154],[217,143],[224,198],[191,218],[141,218],[115,209]],4,0,0);
field("Protect tail",[[0,332],[32,331],[88,351],[88,408],[0,410]],2,0,0);
}else if(name=="held"){
field("Cowlick",[[71,5],[141,-10],[147,32],[89,41]],11,4,.3,.4);
field("Loose curl",[[5,37],[58,31],[76,56],[40,71]],10,2.9,1.4,.82);
field("Ear tuft L",[[-4,174],[29,173],[41,211],[0,224]],8,.6,4,1.61);
field("Ear tuft R",[[246,90],[294,91],[279,142],[250,142]],9,1,-4,1.9);
field("Flow behind left wing",[[1,219],[43,214],[48,271],[23,302],[0,285]],13,5.6,.65,.85);
field("Flow behind right wing",[[257,166],[314,184],[312,236],[278,222]],12,4.6,.7,1.1);
field("Curl L",[[5,283],[69,285],[85,321],[65,355],[12,349]],14,6.8,1.4,1.69);
field("Curl R",[[244,259],[319,256],[319,332],[277,342],[243,307]],12,4.1,1.6,1.91);
field("Pinned grip",[[155,0],[240,0],[246,72],[176,83]],3,0,0);
field("Protect wing L",[[35,277],[80,231],[121,254],[89,287],[46,292]],3,0,0);
field("Protect wing R",[[207,196],[236,190],[295,245],[300,267],[229,262]],3,0,0);
field("Pendant",[[184,147],[202,145],[203,199],[179,197]],9,1.9,.3,1.8);
field("Sleeve L",[[112,258],[133,258],[138,312],[103,304]],10,1.8,.7,1.35);
field("Sleeve R",[[171,256],[194,258],[204,309],[164,311]],10,1.65,.7,1.5);
}else if(name=="sleep"){
field("Crown",[[66,0],[130,-10],[124,32],[72,44]],11,2.6,.3,.95);
field("Loose lock",[[0,155],[47,149],[48,223],[0,221]],14,2.3,1,1.2);
field("Temple curl",[[194,65],[258,75],[252,111],[211,102]],8,.35,2.5,.92);
field("Back hair",[[248,141],[326,126],[324,226],[264,216]],13,2.8,1.5,1.58);
field("Wing inhale",[[208,117],[243,108],[279,144],[248,162],[205,150]],12,.5,2.4,.2);
field("Breath",[[122,179],[204,165],[222,200],[160,208]],13,.4,1.9,.27);
field("Fixed hands",[[71,162],[134,172],[128,197],[69,194]],4,0,0);
}else{
field("Forelock",[[115,-10],[189,-10],[195,30],[137,44]],12,3.7,.4,.63);
field("Cheek curl",[[45,240],[89,229],[93,276],[41,281]],9,1.4,4.2,1.08);
field("Ear jewellery",[[89,249],[112,243],[122,285],[86,284]],7,2.2,.5,1.9);
field("Back curls",[[35,282],[85,273],[85,340],[38,337]],11,3.9,.7,.82);
field("Loose ends",[[79,356],[125,350],[130,397],[72,392]],10,4.1,1.1,1.52);
field("Wing arch",[[52,336],[132,296],[162,338],[62,373]],9,.7,2.5,.2);
field("Fixed grip",[[263,189],[320,188],[320,340],[265,336]],4,0,0);
}
if(name=="standing"){
field("Collar lock",[[126,205],[211,205],[204,231],[130,231]],3,0,0);
field("Fingers lock L",[[75,289],[112,289],[113,322],[75,322]],2,0,0);
field("Fingers lock R",[[211,288],[250,288],[250,321],[212,321]],2,0,0);
}else if(name=="held"){
field("Hand lock",[[109,309],[206,309],[206,347],[109,347]],2,0,0);
}else if(name=="sleep"){
field("Paws lock",[[68,164],[129,170],[129,198],[67,195]],2,0,0);
}
if(name=="standing"){
field("Collar core",[[132,214],[201,214],[198,228],[132,228]],0,0,0);
field("Palm core",[[81,293],[107,293],[107,319],[81,319]],0,0,0);
}else if(name=="sleep"){
field("Paws core",[[87,176],[125,176],[125,190],[87,190]],0,0,0);
}
var map=c.layers.add(ctl);map.enabled=false;map.moveToEnd();
var d=l.property("ADBE Effect Parade").addProperty("ADBE Displacement Map");d.property(1).setValue(map.index);d.property(3).setValue(12);d.property(5).setValue(12);d.property(8).setValue(0);
}
function build(name,n,h,period){
var src=importPNG("motion-"+name),w=320,d=period,rate=n/d;
var cell=app.project.items.addComp(name+" - pose",w,h,1,d,rate);
var raw=cell.layers.add(src);tr(raw,"Anchor Point").setValue([0,0]);
var pp=tr(raw,"Position");for(var i=0;i<n;i++){pp.setValueAtTime(i/rate,[-w*(i%8),-h*Math.floor(i/8)]);pp.setInterpolationTypeAtKey(i+1,KeyframeInterpolationType.HOLD);}
var c=app.project.items.addComp(name+" - finish",w,h,1,d,rate);var pose=c.layers.add(cell);
if(name=="standing"){
blush(c,129,190,24,-7,n);blush(c,201,188,24,7,n);
shine(c,244,131,108,.042,n);shine(c,246,176,60,.145,n);shine(c,187,297,82,.52,n);shine(c,194,351,51,.61,n);
}else if(name=="held"){
blush(c,99,204,21,-20,n);blush(c,161,185,20,-12,n);
shine(c,181,123,98,.21,n);shine(c,192,158,56,.31,n);shine(c,209,378,81,.7,n);
}else if(name=="sleep"){
mask(pose,[[0,42],[44,42],[44,63],[39,84],[40,110],[0,110]]);
for(var j=0;j<3;j++){var z=art(c,"Dream "+(j+1),[[-7,-6],[7,-6],[7,-4],[-3,4],[7,4],[7,7],[-7,7],[-7,4],[3,-3],[-7,-3]],[.41,.25,.54]);
anim(c,z,function(u){var t=(u+j/3)%1;return [16+16*t+3*Math.sin(t*6.28),115-67*t,52+69*t,Math.min(96,500*t,490*(1-t)),-17+8*Math.cos(t*6.28)];},n);}
blush(c,106,172,20,-15,n);blush(c,163,153,20,-11,n);shine(c,184,99,70,.4,n);
}else{
mask(pose,[[0,128],[40,128],[40,229],[0,229]]);
for(var k=-1;k<=1;k++){var ray=art(c,"Attention "+k,[[-10,-6],[9,-3],[9,3],[-10,6],[-12,4],[-12,-4]],[1,.91,.61],[.64,.34,.22]);
anim(c,ray,function(t){var u=(t+1-.04*(k+1))%1;var a=Math.pow(Math.max(0,Math.sin(2*Math.PI*u)),3);return [22+5*Math.abs(k)-5*a,181+k*(19+9*a),82+32*a,88+12*a,-k*31];},n);}
blush(c,186,252,27,-19,n);blush(c,270,219,26,-17,n);shine(c,98,198,100,.49,n);shine(c,106,254,61,.62,n);
}
var init=rig(c,pose,name,n),sheet=app.project.items.addComp("Export "+name,src.width,src.height,1,1,24);
for(var a=0;a<n;a++){var l=sheet.layers.add(c);l.timeRemapEnabled=true;l.property("ADBE Time Remapping").setValueAtTime(0,(a+.01)/rate);pos(l,w*(a%8+.5),h*(Math.floor(a/8)+.5));}
sheet.saveFrameToPng(0,File(dir+"motion-"+name+".png"));log(name+" rendered");return c;}
try{
if(!app.project)app.newProject();
if(app.project.file && app.project.file.parent.fsName==File($.fileName).parent.fsName && /^(Probe|DragonPet)\.aep$/.test(app.project.file.name) && !app.project.dirty)app.project.close(CloseOptions.DO_NOT_SAVE_CHANGES);
if(!app.project)app.newProject();
if(app.project.file||app.project.numItems)throw Error("Please use a blank project");
app.beginSuppressDialogs();
var poses=[build("standing",40,433,4.1),build("held",24,513,2.2),build("sleep",32,284,3.25),build("peek",32,512,3.9)];
var show=app.project.items.addComp("Preview",1280,640,1,8,30);
show.layers.addSolid([.86,.83,.93],"Lilac",1280,640,1);
for(var i=0;i<4;i++){
var c=poses[i],x=162+i*318,y=568-c.height*.48;
var l=show.layers.add(c);l.timeRemapEnabled=true;l.outPoint=8;l.property("ADBE Time Remapping").expression="time % "+c.duration;pos(l,x,y);tr(l,"Scale").setValue([96,96]);
if(i==0){for(var k=0;k<2;k++){
var wing=importPNG("standing-wing-"+(k?"right":"left")),a=show.layers.add(wing),px=k?.652:.373,py=.619;
tr(a,"Anchor Point").setValue([wing.width*px,wing.height*py]);pos(a,x+(px-.5)*307.2,y+(py-.5)*433*.96);
tr(a,"Scale").setValue([30720/wing.width,43300*.96/wing.height]);
tr(a,"Rotate Z").expression=(k?"-":"")+"(4.1*Math.sin(time*Math.PI*4/4.1)+0.7*Math.sin(time*Math.PI*8/4.1))";
}}}
show.openInViewer();app.project.save(File(dir+"DragonPet.aep"));log("done");
}catch(e){log("Error "+e.line+" "+e.toString());}finally{app.endSuppressDialogs(false);}
})();
