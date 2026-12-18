// Dragon Pet: cutout rig. Run in a blank project, next to art/.
// All points are measured in native footage pixels. No input animation is required.
(function(){
var root=File($.fileName).parent.fsName+"/",P,TAU=Math.PI*2,poses=[];
function report(s){$.writeln(s);}
function load(n){var f=P.importFile(new ImportOptions(File(root+"art/"+n+".png")));f.mainSource.alphaMode=AlphaMode.STRAIGHT;return f;}
function prop(l,k){return l.property("ADBE Transform Group").property("ADBE "+k);}
function place(l,a){prop(l,"Anchor Point").setValue(a);prop(l,"Position").setValue(a);}
function polygon(points){
var r=new Shape(),tan=[];for(var i=0;i<points.length;i++)tan.push([0,0]);
r.vertices=points;r.inTangents=tan;r.outTangents=tan;r.closed=true;return r;
}
function matte(l,v,soft,cut){
var m=l.property("ADBE Mask Parade").addProperty("ADBE Mask Atom");
m.property("ADBE Mask Shape").setValue(polygon(v));
if(cut)m.maskMode=MaskMode.SUBTRACT;
if(soft)m.property("ADBE Mask Feather").setValue([soft,soft]);return m;
}
function box(x,y,w,h){return [[x,y],[x+w,y],[x+w,y+h],[x,y+h]];}
function wave(u,lag){var a=u*TAU-lag;return .76*Math.sin(a)+.24*Math.sin(2*a-.52);}
function key(c,l,channel,curve){
var p=prop(l,channel),n=Math.round(c.frameRate*c.duration);
for(var i=0;i<=n;i++)p.setValueAtTime(c.duration*i/n,curve(i/n));}
function swing(c,l,deg,lag){key(c,l,"Rotate Z",function(t){return deg*wave(t,lag);});}
function silhouette(c,label,verts,color,outline){
var a=c.layers.addShape();a.name=label;place(a,[0,0]);var g=a.property("ADBE Root Vectors Group");
g.addProperty("ADBE Vector Shape - Group").property("ADBE Vector Shape").setValue(polygon(verts));
g.addProperty("ADBE Vector Graphic - Fill").property("ADBE Vector Fill Color").setValue(color);
if(outline){var line=g.addProperty("ADBE Vector Graphic - Stroke");line.property("ADBE Vector Stroke Color").setValue(outline);line.property("ADBE Vector Stroke Width").setValue(2);line.property("ADBE Vector Stroke Line Join").setValue(2);}
return a;}
function sparkle(c,x,y,r,phase){
var a=silhouette(c,"Pearl reflection",[[0,-14],[3,-3],[11,0],[3,3],[0,14],[-3,3],[-11,0],[-3,-3]],[1,.99,1],[.77,.63,.9]);
function pulse(t){return Math.pow(Math.max(0,Math.cos((t-phase)*TAU)),9);}
key(c,a,"Scale",function(t){var k=r*(.1+.9*pulse(t));return [k,k];});
key(c,a,"Opacity",function(t){return pulse(t)*100;});
key(c,a,"Position",function(t){return [x+2*wave(t,1),y+3*wave(t,2)];});swing(c,a,32,phase*TAU);}
function tint(c,x,y,deg,delay){
var l=c.layers.addSolid([1,.38,.54],"Cheek warmth",c.width,c.height,1);
matte(l,[[x-18,y],[x-11,y-6],[x+10,y-6],[x+18,y],[x+10,y+6],[x-11,y+6]],9,false);
place(l,[x,y]);prop(l,"Rotate Z").setValue(deg);
key(c,l,"Opacity",function(t){return 19+11*Math.sin(t*TAU-delay);});}
function build(name,h,n,d){
var src=load(name=="standing"?"standing-hair-base":name);
var c=P.items.addComp(name+" | cutout rig",src.width,src.height,1,d,n/d);
var body=c.layers.add(src);body.name="Fixed body, face and grip";
function piece(label,anchor,region,soft){
var l=c.layers.add(src);l.name=label;place(l,anchor);matte(l,region,soft,false);return l;}
function hinge(label,origin,outline,hole,amp,lag,soft){
if(hole)matte(body,hole,0,true);
var a=piece(label,origin,outline,soft||0);swing(c,a,amp,lag);return a;}
function chain(label,origin,bend,upper,tip,hole,amp,delay){
matte(body,hole,0,true);
var a=piece(label+" / root",origin,upper,0),b=piece(label+" / tip",bend,tip,0);
b.parent=a;
swing(c,a,amp*.52,delay);swing(c,b,amp*.93,delay+.82);
}
function breath(anchor,region,amount,lag){
var a=piece("Breathing",anchor,region,13);
key(c,a,"Scale",function(t){var s=wave(t,lag);return [100+.44*s,100+amount*s];});}
function eyelid(x,y,deg){
var a=c.layers.addSolid([1,.92,.92],"Eyelid",480,c.height,1);
matte(a,[[x-33,y-14],[x-12,y-21],[x+20,y-21],[x+32,y-12],[x+30,y+15],[x+8,y+21],[x-25,y+19]],2,false);
var e=piece("Blink / lash",[x,y+7],[[x-42,y-2],[x-29,y-15],[x-8,y-22],[x+26,y-19],[x+33,y-5],[x+30,y+12],[x+11,y+20],[x-24,y+18]],1);
function blink(t){var p=Math.abs(t-.8);return p<.05?.5+.5*Math.cos(Math.PI*p/.05):0;}
key(c,a,"Opacity",function(t){return Math.min(100,blink(t)*220);});
key(c,e,"Scale",function(t){return [100,100-87*blink(t)];});
var lid=silhouette(c,"Closed lash",[[ -34,-3],[-26,-2],[-14,0],[0,1],[16,0],[27,-3],[32,-3],[25,2],[13,5],[0,6],[-15,5],[-28,2]],[.26,.1,.23]);
prop(lid,"Position").setValue([x,y+5]);prop(lid,"Rotate Z").setValue(deg);
key(c,lid,"Opacity",function(t){return 100*Math.pow(blink(t),2);});}
if(name=="standing"){
hinge("Crown",[225,74],[[180,0],[307,0],[305,65],[232,65],[226,73],[199,74]],[[184,0],[306,0],[306,60],[196,60]],7,.63);
hinge("Temple L",[106,248],[[26,218],[106,219],[97,261],[94,288],[22,289]],box(32,218,60,65),-6,.74);
hinge("Temple R",[410,245],[[407,217],[474,215],[474,278],[429,280],[421,263],[406,246]],box(429,220,47,55),6,1.2);
chain("Hair L",[110,348],[93,427],[[0,344],[81,347],[119,365],[128,411],[121,440],[36,451],[0,438]],[[0,430],[108,424],[110,486],[96,499],[57,499],[20,476]],[[6,364],[65,376],[96,390],[94,476],[92,497],[36,493],[0,463]],5.2,.2);
chain("Hair R",[397,357],[411,431],[[385,351],[413,359],[478,361],[480,448],[391,441]],[[390,416],[480,418],[478,481],[431,497],[397,498],[392,470]],[[429,375],[479,369],[480,491],[400,500],[406,449],[413,403]],-4.4,.66);
hinge("Face lock L",[160,309],[[131,311],[173,312],[192,354],[182,383],[126,386]],null,2.9,1.52,6);
hinge("Face lock R",[328,309],[[313,314],[344,313],[358,379],[311,382]],null,-3.1,1.87,6);
hinge("Flower pendant",[368,249],box(358,245,28,72),null,3.1,1.89,4);
chain("Tail",[111,574],[34,562],[[17,547],[68,551],[95,547],[109,574],[95,606],[7,614]],[[0,484],[54,491],[49,555],[0,566]],[[0,491],[49,494],[49,537],[65,547],[83,543],[79,603],[0,610]],4.6,1.32);
breath([241,419],box(214,356,62,65),1.65,.1);
piece("Fixed collar",[247,333],box(211,321,75,25),1);
piece("Fixed left fingers",[147,458],box(124,437,42,43),1);
hinge("Silver chain",[297,475],box(283,473,28,72),null,2.6,1.1,5);
eyelid(193,262,-5);eyelid(301,259,5);
tint(c,192,286,-9,.2);tint(c,307,283,9,.2);
sparkle(c,372,195,100,.14);sparkle(c,365,263,56,.23);sparkle(c,288,449,75,.61);sparkle(c,295,524,46,.69);
for(var side=0;side<2;side++){
var w=c.layers.add(load("standing-wing-"+(side?"right":"left")));
place(w,[480*(side?.652:.373),c.height*.619]);w.name=side?"Wing R":"Wing L";
key(c,w,"Rotate Z",function(t){var v=TAU*2*t;return (side?-1:1)*(4*Math.sin(v)+.72*Math.sin(v*2-.25));});
key(c,w,"Scale",function(t){return [100-.65*Math.cos(2*TAU*t),100+1.7*Math.cos(2*TAU*t-.55)];});}
}
else if(name=="held"){
hinge("Crown",[153,76],[[111,0],[211,0],[209,61],[150,78],[116,78]],box(110,0,101,64),-5.4,.74);
hinge("Side curl",[69,122],[[33,46],[109,49],[107,97],[78,128],[38,110]],[[28,46],[115,45],[106,101],[65,108],[31,98]],6.4,1.12);
hinge("Loose strand",[55,302],[[3,251],[49,253],[55,295],[54,321],[1,331]],box(0,259,46,60),-7,1.2);
chain("Trailing hair L",[111,416],[77,461],[[15,417],[85,416],[116,434],[109,468],[23,477]],[[46,449],[106,446],[113,490],[99,511],[53,513]],[[15,425],[63,430],[79,480],[95,490],[87,509],[41,509],[18,476]],5.6,.6);
chain("Trailing hair R",[423,329],[439,409],[[410,327],[438,329],[480,360],[480,423],[426,418],[411,390]],[[406,395],[472,394],[475,465],[413,462],[395,435]],[[438,351],[480,360],[480,461],[429,470],[416,444],[429,392]],-4.1,.98);
chain("Tail",[334,645],[327,709],[[298,642],[363,646],[367,715],[302,717]],[[253,706],[311,706],[367,706],[369,769],[252,769]],[[302,662],[372,657],[373,769],[250,769],[246,701],[298,695]],5.1,2);
hinge("Ear tassel",[287,238],box(277,234,27,65),null,2.8,1.9,4);
hinge("Bell sleeve L",[182,368],[[171,373],[198,372],[215,445],[161,444]],null,1.8,1.2,7);
hinge("Bell sleeve R",[285,365],[[270,371],[302,371],[316,439],[260,442]],null,1.9,1.47,7);
hinge("Pendant",[321,448],box(311,449,23,74),null,3.2,1.62,5);
tint(c,151,310,-18,.4);tint(c,242,279,-12,.4);
sparkle(c,264,184,92,.31);sparkle(c,288,246,56,.41);sparkle(c,308,566,75,.81);
}else if(name=="sleep"){
matte(body,[[0,66],[62,66],[61,130],[58,162],[0,165]],0,true);
hinge("Crown",[136,71],[[96,0],[193,0],[185,48],[127,71],[97,65]],box(100,0,96,48),4.2,.92);
hinge("Temple curl",[314,138],[[317,109],[389,106],[379,169],[350,167],[320,150]],box(339,110,40,52),4.5,1.1);
chain("Dream hair",[422,252],[448,280],[[421,234],[477,245],[480,292],[436,296]],[[424,272],[480,269],[480,326],[439,325],[426,305]],[[447,251],[480,260],[480,325],[444,323]],-3.9,1.29);
hinge("Sleeping fringe",[61,279],[[8,279],[49,272],[66,299],[67,347],[34,354],[0,328]],[[0,287],[38,285],[43,324],[55,336],[52,356],[0,353]],3.2,1.63);
breath([258,310],[[184,291],[250,240],[280,243],[311,287],[294,307],[186,319]],2.9,.21);
hinge("Wing inhale",[323,263],[[316,210],[344,208],[381,223],[403,269],[380,259],[346,270],[326,260]],null,-1.8,.34,6);
hinge("Wing echo",[352,217],[[352,176],[373,174],[428,202],[436,236],[360,214]],null,-1.6,.72,5);
tint(c,150,253,-20,1);tint(c,239,228,-14,1);sparkle(c,270,138,67,.56);
for(var z=0;z<3;z++){
var zz=silhouette(c,"Drifting Z "+z,[[-10,-8],[9,-8],[9,-5],[-5,6],[10,6],[10,10],[-10,10],[-10,6],[4,-4],[-10,-4]],[.41,.25,.5]);
function sleepTime(t){return (t+z/3)%1;}
key(c,zz,"Opacity",function(t){var u=sleepTime(t);return Math.min(96,u*500,(1-u)*500);});
key(c,zz,"Position",function(t){var u=sleepTime(t);return [23+20*u+6*Math.sin(u*TAU),164-94*u];});
key(c,zz,"Scale",function(t){var s=54+66*sleepTime(t);return [s,s];});
key(c,zz,"Rotate Z",function(t){return -17+6*Math.sin(TAU*sleepTime(t));});}
}else{
matte(body,box(0,195,70,142),0,true);
hinge("Crown",[216,89],[[179,0],[290,0],[290,52],[213,89],[181,75]],box(178,0,108,64),4.8,.9);
hinge("Temple flick",[129,372],[[67,355],[128,339],[137,370],[124,408],[71,421]],box(58,367,59,52),-5.5,.8);
hinge("Bell",[158,365],box(141,356,36,75),null,2.1,1.5,5);
hinge("Side curl",[128,478],[[72,436],[103,432],[120,478],[142,509],[111,529],[72,518]],[[63,441],[104,444],[108,493],[113,513],[66,518]],4.2,1.4);
hinge("Wing pulse",[238,449],[[97,540],[142,490],[203,457],[240,441],[254,468],[223,505],[194,550],[140,535]],null,1.1,.48,8);
hinge("Underwing lock",[212,567],[[187,575],[229,576],[228,625],[186,658],[154,646]],[[173,627],[199,622],[195,643],[168,650]],3.1,1.9,3);
chain("Tail",[218,697],[111,678],[[88,654],[128,643],[178,660],[207,657],[235,693],[214,730],[86,729]],[[54,582],[131,584],[118,652],[122,684],[91,716],[53,696]],[[50,577],[131,580],[125,638],[143,661],[177,663],[183,733],[50,732]],3.7,2.1);
tint(c,277,373,-18,1.1);tint(c,401,332,-12,1.1);sparkle(c,150,297,90,.55);sparkle(c,155,379,46,.64);
for(var r=-1;r<=1;r++){
var a=silhouette(c,"Alert "+r,[[-15,-9],[15,-5],[15,5],[-15,9],[-17,7],[-17,-7]],[1,.91,.65],[.65,.33,.18]);
function pop(t){return Math.pow(Math.max(0,Math.cos(TAU*(t-.18-r*.045))),5);}
prop(a,"Rotate Z").setValue(-29*r);
key(c,a,"Position",function(t){return [34+7*Math.abs(r)-8*pop(t),273+r*(32+9*pop(t))];});
key(c,a,"Scale",function(t){var v=84+31*pop(t);return [v,v];});
key(c,a,"Opacity",function(t){return 88+12*pop(t);});}
}
var atlas=P.items.addComp("Export "+name,2560,h*n/8,1,1,24);
for(var frame=0;frame<n;frame++){
var tile=atlas.layers.add(c);tile.timeRemapEnabled=true;
tile.property("ADBE Time Remapping").setValueAtTime(0,frame*d/n);
prop(tile,"Position").setValue([320*(frame%8+.5),h*(Math.floor(frame/8)+.5)]);
prop(tile,"Scale").setValue([32000/c.width,h*100/c.height]);
}
atlas.saveFrameToPng(0,File(root+"motion-"+name+".png"));
poses.push(c);report(name+" "+c.numLayers+" layers");}
try{
P=app.project||app.newProject();
if(P.file||P.numItems)throw Error("Not blank. items="+P.numItems+" file="+!!P.file+" dirty="+P.dirty);
app.beginSuppressDialogs();
build("standing",433,40,4.1);build("held",513,24,2.2);build("sleep",284,32,3.25);build("peek",512,32,3.9);
var show=P.items.addComp("Preview",1440,720,1,8,30);
show.layers.addSolid([.85,.82,.93],"Lavender",1440,720,1);
for(var i=0;i<4;i++){var c=poses[i],l=show.layers.add(c);
l.timeRemapEnabled=true;l.outPoint=8;l.property("ADBE Time Remapping").expression="time%"+c.duration;
prop(l,"Position").setValue([180+i*360,635-c.height*.355]);prop(l,"Scale").setValue([71,71]);}
show.openInViewer();show.saveFrameToPng(.85,File(root+"review.png"));P.save(File(root+"DragonRig.aep"));report("done");
}catch(e){alert(e.line+" "+e.toString());}finally{app.endSuppressDialogs(false);}
})();
