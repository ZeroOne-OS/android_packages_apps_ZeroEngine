// SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
// SPDX-License-Identifier: Apache-2.0

// A street seen from behind a runner: everything follows from the time, so any moment can be
// drawn again exactly. That gives the true picture to compare a made frame with.
pub const SCENE: &str = r#"#version 320 es
precision highp float;
uniform vec2 R; uniform float T; uniform int L; uniform float S;
in vec2 uv; out vec4 o;
float h1(vec2 p){p=fract(p*vec2(.1031,.1137));p+=dot(p,p.yx+33.33);return fract((p.x+p.y)*p.x*17.);}
float n2(vec2 p){vec2 i=floor(p),f=fract(p);f=f*f*(3.-2.*f);
 return mix(mix(h1(i),h1(i+vec2(1,0)),f.x),mix(h1(i+vec2(0,1)),h1(i+vec2(1,1)),f.x),f.y);}
bool box(vec3 ro,vec3 rd,vec3 c,vec3 b,inout float t,out vec3 n){
 vec3 m=1./rd,k=abs(m)*b,q=-m*(ro-c),a=q-k,z=q+k;float N=max(max(a.x,a.y),a.z),F=min(min(z.x,z.y),z.z);
 if(N>F||F<0.||N>t||N<0.)return false; t=N; n=-sign(rd)*step(a.yzx,a.xyz)*step(a.zxy,a.xyz); return true;}
vec3 sky(vec3 d){float s=max(dot(d,normalize(vec3(.4,.35,.8))),0.);
 vec3 c=mix(vec3(.95,.72,.55),vec3(.25,.45,.8),smoothstep(0.,.5,d.y));
 c+=vec3(1.,.8,.5)*pow(s,64.); return mix(c,vec3(1),.35*smoothstep(.5,.8,n2(d.xz/max(d.y,.05)*2.)));}
vec3 view(vec2 p){
 float z=T*9.*S, yaw=(.30*sin(T*.8)+.75*sin(T*2.1)*smoothstep(.6,1.,sin(T*.45)))*S;
 vec3 me=vec3(1.2*sin(T*.6*S),0.,z);
 float cy=cos(yaw),sy=sin(yaw);
 vec3 fw=vec3(sy,-.12,cy), rt=vec3(cy,0.,-sy); fw=normalize(fw); vec3 up=cross(fw,rt);
 vec3 ro=me+vec3(0,2.6+.05*sin(T*11.),0)-vec3(sy,0,cy)*5.2, rd=normalize(p.x*rt+p.y*up+1.35*fw);
 float t=1e4; vec3 col=sky(rd),n,nn; int hit=0; vec3 bc=vec3(0);
 if(rd.y<0.){t=-ro.y/rd.y;hit=1;n=vec3(0,1,0);}
 vec2 cell=floor(ro.xz/10.),st=sign(rd.xz),inv=1./rd.xz,side=((cell+max(st,0.))*10.-ro.xz)*inv,dl=abs(10.*inv);
 for(int i=0;i<34;i++){
  if(abs(cell.x+.5)>1.){float h=5.+22.*h1(cell); vec3 c=vec3(cell.x*10.+5.,h*.5,cell.y*10.+5.);
   if(box(ro,rd,c,vec3(4.2,h*.5,4.2),t,nn)){hit=2;n=nn;bc=vec3(cell,h);break;}}
  if(side.x<side.y){if(side.x>t)break;side.x+=dl.x;cell.x+=st.x;}else{if(side.y>t)break;side.y+=dl.y;cell.y+=st.y;}}
 for(int i=0;i<6;i++){float f=float(i),sp=(i%2==0?-16.:13.)*S; float q=mod(f*31.+T*sp-z+40.,150.)-40.+z;
  vec3 c=vec3(i%2==0?-5.:5.,.75,q);
  if(box(ro,rd,c,vec3(.95,.55,2.1),t,nn)){hit=3;n=nn;bc=.35+.6*cos(vec3(0,2,4)+f*1.7);}
  if(box(ro,rd,c+vec3(0,.85,-.2),vec3(.8,.4,1.1),t,nn)){hit=3;n=nn;bc=vec3(.08,.1,.13);}}
 float w=sin(T*11.)*.45;
 if(box(ro,rd,me+vec3(0,1.25,0),vec3(.32,.42,.18),t,nn)){hit=4;n=nn;bc=vec3(.95,.35,.1);}
 if(box(ro,rd,me+vec3(0,1.92,0),vec3(.17,.2,.17),t,nn)){hit=4;n=nn;bc=vec3(.9,.7,.55);}
 for(int i=0;i<2;i++){float s=i==0?1.:-1.;
  if(box(ro,rd,me+vec3(.17*s,.42,w*s*.6),vec3(.12,.42,.14),t,nn)){hit=4;n=nn;bc=vec3(.12,.16,.3);}
  if(box(ro,rd,me+vec3(.44*s,1.2,-w*s*.7),vec3(.09,.36,.1),t,nn)){hit=4;n=nn;bc=vec3(.9,.7,.55);}}
 if(hit==0)return col;
 vec3 P=ro+rd*t; float li=.45+.55*max(dot(n,normalize(vec3(.4,.8,.35))),0.); vec3 c;
 if(hit==1){float a=n2(P.xz*3.)*.5+n2(P.xz*11.)*.5; c=vec3(.2,.2,.22)*(.7+.6*a);
  if(abs(P.x)>8.)c=vec3(.5,.48,.45)*(.7+.4*a)*(step(.06,fract(P.x))*step(.06,fract(P.z))*.4+.6);
  if(abs(P.x)<.12&&fract(P.z*.2)<.5)c=vec3(.9);
  if(abs(abs(P.x)-7.6)<.1)c=vec3(.85,.7,.2);
  if(length(P.xz-me.xz)<.55)c*=.5;}
 else if(hit==2){vec2 q=abs(n.x)>.5?P.zy:P.xy; vec2 g=q*vec2(.9,.6),f=fract(g);
  c=.45+.35*cos(vec3(0,.6,1.1)+h1(bc.xy)*6.); c*=.8+.3*n2(q*5.);
  if(f.x>.2&&f.x<.8&&f.y>.25&&f.y<.8&&n.y<.5)c=mix(vec3(.12,.17,.25),vec3(1.,.85,.5),step(.72,h1(floor(g)+bc.xy)));}
 else c=bc;
 return mix(c*li,vec3(.85,.72,.62),1.-exp(-t*.0065));}
void main(){vec3 c=vec3(0);
 for(int i=0;i<L;i++){vec2 j=L==1?vec2(0):vec2(fract(float(i)*.618),fract(float(i)*.382+.25))-.5;
  c+=view(((uv*R+j)*2.-R)/R.y);}
 o=vec4(c/float(L),1.);}
"#;

// The fixed controls a phone game draws over the picture.
pub const HUD: &str = r#"#version 320 es
precision highp float;
uniform vec2 R; uniform float T;
in vec2 uv; out vec4 o;
float seg(vec2 p,int d){ // seven-segment digit in 0..1 x 0..2
 int m=int[10](0x3f,0x06,0x5b,0x4f,0x66,0x6d,0x7d,0x07,0x7f,0x6f)[d]; float a=0.; const float w=.13;
 vec4 s[7]=vec4[7](vec4(.5,1.9,.38,w),vec4(.9,1.45,w,.38),vec4(.9,.55,w,.38),vec4(.5,.1,.38,w),vec4(.1,.55,w,.38),vec4(.1,1.45,w,.38),vec4(.5,1.,.38,w));
 for(int i=0;i<7;i++)if((m>>i&1)==1){vec2 q=abs(p-s[i].xy)-s[i].zw;a=max(a,step(max(q.x,q.y),0.));} return a;}
float num(vec2 p,int v,int n){float a=0.;for(int i=0;i<n;i++){a=max(a,seg(p-vec2(float(n-1-i)*1.45,0),v%10));v/=10;}return a;}
void put(inout vec4 c,vec3 k,float a){c=vec4(mix(c.rgb*c.a,k,a)/max(c.a+a-c.a*a,1e-4),c.a+a-c.a*a);}
float ring(vec2 p,float r,float w){return smoothstep(.004,0.,abs(length(p)-r)-w);}
float disc(vec2 p,float r){return smoothstep(.004,0.,length(p)-r);}
float rect(vec2 p,vec2 b){vec2 q=abs(p)-b;return step(max(q.x,q.y),0.);}
void main(){vec2 p=(uv*R*2.-R)/R.y; float X=R.x/R.y; vec4 c=vec4(0);
 vec2 q=p-vec2(-X+.62,.86); put(c,vec3(0),.45*rect(q,vec2(.5,.045)));
 float hp=.55+.3*sin(T*.5); put(c,vec3(.2,.85,.35),rect(q-vec2(-.48*(1.-hp),0),vec2(.48*hp,.028)));
 q=p-vec2(X-.32,.66); put(c,vec3(.05,.1,.12),.6*disc(q,.25)); put(c,vec3(1),.9*ring(q,.25,.004));
 for(int i=0;i<5;i++){float a=T*.35+float(i)*1.9;put(c,vec3(1.,.3,.25),disc(q-vec2(cos(a),sin(a))*(.06+.035*float(i)),.013));}
 put(c,vec3(1),disc(q,.016));
 q=p-vec2(-X+.5,-.5); put(c,vec3(1),.16*disc(q,.27)); put(c,vec3(1),.6*ring(q,.27,.005));
 put(c,vec3(1),.55*disc(q-.09*vec2(sin(T*.6),.9),.1));
 for(int i=0;i<4;i++){float a=1.75+float(i)*.5; q=p-vec2(X-.3,-.68)-vec2(cos(a),sin(a))*.42;
  put(c,vec3(.1,.12,.2),.55*disc(q,.095)); put(c,vec3(1),.85*ring(q,.095,.005)); put(c,vec3(1),num(q*18.+vec2(.5,1.),i+1,1));}
 q=p-vec2(X-.3,-.68); put(c,vec3(.9,.4,.1),.75*disc(q,.16)); put(c,vec3(1),ring(q,.16,.006)); put(c,vec3(1),num(q*13.+vec2(1.2,1.),30-int(mod(T*4.,30.)),2));
 put(c,vec3(1),.9*max(rect(abs(p)-vec2(.035,0),vec2(.015,.003)),rect(abs(p)-vec2(0,.035),vec2(.003,.015))));
 q=p-vec2(-.12,.8); put(c,vec3(1),num(q*20.,int(T),4));
 o=c;}
"#;
