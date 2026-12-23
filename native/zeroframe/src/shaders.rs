// SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
// SPDX-License-Identifier: Apache-2.0

//! The shaders that find the motion between two frames and draw the one in the middle.

pub const VERT: &str = r#"#version 320 es
out vec2 uv;
void main(){ vec2 p=vec2((gl_VertexID<<1)&2, gl_VertexID&2); uv=p; gl_Position=vec4(p*2.-1.,0.,1.); }
"#;

// A window can hold its colours as light (sRGB): they are read and written as such, which is what
// see-through controls were mixed in. To compare colours as eyes do, TO_EYE takes the root of them and
// TO_LIGHT undoes it; for an ordinary window both do nothing. No macro may share its name with
// anything in a shader, followed by a bracket or not: Adreno's compiler does not tell them apart.
pub const PLAIN: &str = "#version 320 es\n#define TO_EYE(c) (c)\n#define TO_LIGHT(c) (c)\n";
pub const LIGHT: &str = "#version 320 es\n#define TO_EYE(c) sqrt(c)\n#define TO_LIGHT(c) ((c)*(c))\n";

pub const COPY: &str = r#"#version 320 es
precision highp float;
uniform sampler2D A; in vec2 uv; out vec4 o; void main(){o=texture(A,uv);}
"#;

// Brightness only, each texel the mean of what is under it. M 0: a quarter of the size, 4x4 pixels
// through four smooth samples. M 1: half the size of the level before.
pub const LUMA: &str = r#"
precision mediump float;
uniform sampler2D A; uniform int M; out vec4 o;
void main(){highp vec2 px=1./vec2(textureSize(A,0)),p=floor(gl_FragCoord.xy); vec3 c=vec3(0);
 if(M==0){for(int i=0;i<4;i++)c+=TO_EYE(texture(A,(p*4.+1.+2.*vec2(i&1,i>>1))*px).rgb); o=vec4(dot(c,vec3(.299,.587,.114))*.25);}
 else o=vec4(texture(A,(p*2.+1.)*px).r);}
"#;

// The samplers for motion are highp: the default for sampler2D is lowp, too coarse for distances.
// Where each 8x8 block of C went in R, in texels of this level: xy the way, z how well it fits.
// M 0: the smallest level, every way within 4 texels. M 1: what the level below found around the
// block, then a step of one. M 2: what the neighbours found, then finer than a texel.
pub const SEARCH: &str = r#"#version 320 es
precision highp float;
uniform highp sampler2D C,R,Q; uniform int M; out vec4 o;
vec4 mine[16]; ivec2 at; vec2 sc,sr; vec2 best; float cost; vec2 near,last=vec2(1e3); float weight;
float fit(vec2 v){float e=0.; vec2 b=vec2(at)+v+1.;
 for(int i=0;i<16;i++){vec4 d=abs(mine[i]-textureGather(R,(b+vec2(i&3,i>>2)*2.)*sr)); e+=d.x+d.y+d.z+d.w;}
 return e*(1./64.);}
void consider(vec2 v){if(v==best||v==last)return; last=v; float c=fit(v)+weight*(abs(v.x-near.x)+abs(v.y-near.y)); if(c<cost){cost=c;best=v;}}
vec2 from(ivec2 b){return texelFetch(Q,clamp(b,ivec2(0),textureSize(Q,0)-1),0).xy;}
void main(){ivec2 b=ivec2(gl_FragCoord.xy); at=b*8; sc=1./vec2(textureSize(C,0)); sr=1./vec2(textureSize(R,0));
 for(int i=0;i<16;i++)mine[i]=textureGather(C,(vec2(at)+1.+vec2(i&3,i>>2)*2.)*sc);
 best=vec2(0); near=vec2(0); weight=.0006;
 if(M==0){cost=fit(best)-.001;
  for(int y=-4;y<=4;y++)for(int x=-4;x<=4;x++)consider(vec2(x,y));}
 else if(M==1){ivec2 h=b>>1,s=(b&1)*2-1; near=round(from(h)*2.); weight=.0012; cost=fit(best)+weight*(abs(near.x)+abs(near.y))-.001;
  consider(near); consider(round(from(h+ivec2(s.x,0))*2.)); consider(round(from(h+ivec2(0,s.y))*2.)); consider(round(from(h+s)*2.));
  consider(round(from(h-ivec2(s.x,0))*2.)); consider(round(from(h-ivec2(0,s.y))*2.));
  for(int k=0;k<2;k++){vec2 c=best; for(int i=0;i<9;i++)if(i!=4)consider(c+vec2(i%3-1,i/3-1)); if(best==c)break;}}
 else{vec2 n[9]; for(int i=0;i<9;i++)n[i]=from(b+ivec2(i%3-1,i/3-1));
  float l=1e9; for(int i=0;i<9;i++){float d=0.; for(int j=0;j<9;j++)d+=abs(n[i].x-n[j].x)+abs(n[i].y-n[j].y); if(d<l){l=d;near=n[i];}}
  weight=.0016; best=n[4]; cost=fit(best)+weight*(abs(best.x-near.x)+abs(best.y-near.y));
  for(int i=0;i<9;i++)if(i!=4)consider(n[i]);
  float e=fit(best),l0=fit(best-vec2(1,0)),r0=fit(best+vec2(1,0)),d0=fit(best-vec2(0,1)),u0=fit(best+vec2(0,1));
  if(best!=vec2(0)){vec2 k=vec2(l0+r0,d0+u0)-2.*e; vec2 g=.5*vec2(l0-r0,d0-u0);
   best+=vec2(k.x>.004?clamp(g.x/k.x,-.5,.5):0.,k.y>.004?clamp(g.y/k.y,-.5,.5):0.);}}
 o=vec4(best,fit(best),1.);}
"#;

// Which way the picture went around each pixel, for a frame between A (before) and B (after), at a
// third of the size. F holds where the blocks of A went, G where those of B came from. Every vector
// around the pixel is a guess; the one for which both real frames show the same thing wins.
// Standing still is always a guess too, and wins a tie. z: how badly the best one fits.
pub const CHOOSE: &str = r#"
precision highp float;
uniform mediump sampler2D A,B; uniform highp sampler2D F,G; uniform float P; uniform vec2 K; in vec2 uv; out vec4 o;
vec2 px,seen=vec2(9); mediump float best;
void guess(vec2 v,mediump float extra){if(all(lessThan(abs(v-seen),px*.6)))return; vec2 x=uv-P*v,y=uv+(1.-P)*v; mediump vec3 d=abs(TO_EYE(texture(A,x).rgb)-TO_EYE(texture(B,y).rgb));
 for(int i=0;i<4;i++){vec2 e=px*vec2[4](vec2(4,1.5),vec2(-4,-1.5),vec2(1.5,-4),vec2(-1.5,4))[i]; d+=.5*abs(TO_EYE(texture(A,x+e).rgb)-TO_EYE(texture(B,y+e).rgb));}
 vec2 u=step(.5,abs(x-.5))+step(.5,abs(y-.5)); mediump float e=d.r+d.g+d.b+u.x+u.y+extra; if(e<best){best=e;seen=v;}}
vec2 f(vec2 q){return texelFetch(F,clamp(ivec2(q*vec2(textureSize(F,0))),ivec2(0),textureSize(F,0)-1),0).xy*K;}
vec2 g(vec2 q){return -texelFetch(G,clamp(ivec2(q*vec2(textureSize(G,0))),ivec2(0),textureSize(G,0)-1),0).xy*K;}
void main(){px=1./vec2(textureSize(A,0)); best=1e4; guess(vec2(0),-.02); vec2 s=1./vec2(textureSize(F,0));
 vec2 f0=f(uv),g0=g(uv);
 // Where a guess already fits, which is most of the picture, the neighbours are not asked
 for(int i=0;i<5&&best>.1;i++){vec2 q=s*vec2[5](vec2(0),vec2(.8,0),vec2(-.8,0),vec2(0,.8),vec2(0,-.8))[i];
  guess(f(uv+q-P*f0),.004*float(i)); guess(g(uv+q+(1.-P)*g0),.004*float(i));}
 o=vec4(seen/px,best,1.);}
"#;

// The frame between A and B at full size, along the ways W that were chosen. Where the four
// around the pixel don't agree, the one that fits this pixel best is taken. With APART, what lay
// on top of B in the finished frame T is put back on it: H says how see-through that is.
pub const BETWEEN: &str = r#"
precision highp float;
uniform mediump sampler2D A,B; uniform highp sampler2D W; uniform float P; in vec2 uv; out vec4 o;
#ifdef APART
uniform mediump sampler2D T; uniform highp sampler2D H;
#endif
void main(){vec2 px=1./vec2(textureSize(A,0)); ivec2 m=textureSize(W,0)-1; vec2 at=uv*vec2(textureSize(W,0))-.5; ivec2 b=ivec2(floor(at)),n=b+ivec2(step(.5,fract(at)));
 vec3 w=texelFetch(W,clamp(n,ivec2(0),m),0).xyz; mediump vec3 p=TO_EYE(texture(A,uv-P*w.xy*px).rgb),q=TO_EYE(texture(B,uv+(1.-P)*w.xy*px).rgb); mediump float e=dot(abs(p-q),vec3(1)),z=w.z;
 if(e>.05)for(int i=0;i<4;i++){vec3 k=texelFetch(W,clamp(b+ivec2(i&1,i>>1),ivec2(0),m),0).xyz; if(abs(k.x-w.x)+abs(k.y-w.y)<1.)continue;
  mediump vec3 p2=TO_EYE(texture(A,uv-P*k.xy*px).rgb),q2=TO_EYE(texture(B,uv+(1.-P)*k.xy*px).rgb); mediump float e2=dot(abs(p2-q2),vec3(1))+.03; if(e2<e){e=e2;p=p2;q=q2;z=k.z;}}
 mediump vec3 c=mix(mix(p,q,P),P<.5?p:q,smoothstep(.3,.8,max(z,e*3.))); c=TO_LIGHT(c);
#ifdef APART
 ivec2 i=ivec2(gl_FragCoord.xy); mediump vec3 s=texelFetch(B,i,0).rgb,f=texelFetch(T,i,0).rgb;
 if(dot(abs(TO_EYE(f)-TO_EYE(s)),vec3(1))>.012){vec2 h=texelFetch(H,i,0).xy; mediump float k=h.y>2e-4?clamp(h.x/h.y,0.,1.):0.; c=clamp(f-k*s+k*c,0.,1.);}
#endif
 o=vec4(c,1.);}
"#;

// How see-through what lies on top of the picture is, from the picture before it (S) and the
// finished one (F) of two real frames: x/y is how much of S still shows. Sums over the last ones.
pub const SOLVE: &str = r#"
precision highp float;
uniform mediump sampler2D S0,S1,F0,F1; uniform highp sampler2D H; out vec4 o;
void main(){ivec2 p=ivec2(gl_FragCoord.xy); vec3 s1=texelFetch(S1,p,0).rgb,f1=texelFetch(F1,p,0).rgb;
 if(dot(abs(TO_EYE(f1)-TO_EYE(s1)),vec3(1))<.012){o=vec4(0);return;}  // nothing on top here
 vec3 s0=texelFetch(S0,p,0).rgb,f0=texelFetch(F0,p,0).rgb; vec2 h=texelFetch(H,p,0).xy;
 vec3 x=s1-s0,y=f1-f0; float k=h.y>1e-4?clamp(h.x/h.y,0.,1.):0.;
 float keep=h.y>1e-4&&dot(abs((f1-k*s1)-(f0-k*s0)),vec3(1))>.12?0.:.9;  // what is on top changed
 o=vec4(h.x*keep+dot(x,y),h.y*keep+dot(x,x),0.,1.);}
"#;
