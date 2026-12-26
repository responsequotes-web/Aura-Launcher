/* ---------- 3D depth wallpaper: per-pixel warp of the photo by a 256x256 depth map, driven by device tilt ---------- */
(()=>{
const AMT=.035,PIVOT=.35,SUBJECT=.9;   // warp strength, depth that stays still, depth of the cut-out subject
const wall=$('#wall');
let cv=null,gl=null,uScale,uTilt,tex=[],key='',box=[1,1],ready=false,dead=false,token=0,motion=false;
let x=0,y=0,vx=0,vy=0,lx=9,ly=9,last=0;
const VS='attribute vec2 p;varying vec2 v;void main(){v=vec2(p.x*.5+.5,.5-p.y*.5);gl_Position=vec4(p,0.,1.);}';
const FS=`precision mediump float;varying vec2 v;uniform sampler2D img,dep;uniform vec2 sc,tilt;
void main(){vec2 uv=(v-.5)*sc+.5;float d=texture2D(dep,uv).r;
 vec3 c=texture2D(img,clamp(uv-tilt*(d-${PIVOT})*${AMT},0.,1.)).rgb;
 float a=v.y<.3?mix(.533,.133,v.y/.3):v.y<.55?.133:mix(.133,.667,(v.y-.55)/.45);   // same shading as the flat wallpaper
 gl_FragColor=vec4(c*(1.-a),1.);}`;

function init(){
 cv=document.createElement('canvas');cv.style.cssText='position:absolute;left:0;top:0;width:100%;height:100%;border-radius:inherit;pointer-events:none;display:none';
 gl=cv.getContext('webgl',{alpha:false,antialias:false,depth:false,powerPreference:'low-power'});
 if(!gl)return false;
 const pr=gl.createProgram();
 for(const[t,s]of[[gl.VERTEX_SHADER,VS],[gl.FRAGMENT_SHADER,FS]]){const o=gl.createShader(t);gl.shaderSource(o,s);gl.compileShader(o);gl.attachShader(pr,o)}
 gl.linkProgram(pr);if(!gl.getProgramParameter(pr,gl.LINK_STATUS))return false;
 gl.useProgram(pr);
 gl.bindBuffer(gl.ARRAY_BUFFER,gl.createBuffer());gl.bufferData(gl.ARRAY_BUFFER,new Float32Array([-1,-1,3,-1,-1,3]),gl.STATIC_DRAW);
 const p=gl.getAttribLocation(pr,'p');gl.enableVertexAttribArray(p);gl.vertexAttribPointer(p,2,gl.FLOAT,false,0,0);
 uScale=gl.getUniformLocation(pr,'sc');uTilt=gl.getUniformLocation(pr,'tilt');
 gl.uniform1i(gl.getUniformLocation(pr,'dep'),1);
 tex=[0,1].map(i=>{const t=gl.createTexture();gl.activeTexture(gl.TEXTURE0+i);gl.bindTexture(gl.TEXTURE_2D,t);
  for(const[k,val]of[[gl.TEXTURE_WRAP_S,gl.CLAMP_TO_EDGE],[gl.TEXTURE_WRAP_T,gl.CLAMP_TO_EDGE],[gl.TEXTURE_MIN_FILTER,gl.LINEAR],[gl.TEXTURE_MAG_FILTER,gl.LINEAR]])gl.texParameteri(gl.TEXTURE_2D,k,val);return t});
 cv.addEventListener('webglcontextlost',e=>{e.preventDefault();ready=false;key='';cv.remove();cv=gl=null});
 wall.insertBefore(cv,wall.firstChild);return true}

/* soft vertical gradient (near at the bottom centre), with the subject raised above it when there is a cut-out */
function depthMap(cut){const c=document.createElement('canvas');c.width=c.height=256;const g=c.getContext('2d');
 const l=g.createLinearGradient(0,0,0,256);l.addColorStop(0,'#141414');l.addColorStop(1,'#999');g.fillStyle=l;g.fillRect(0,0,256,256);
 const r=g.createRadialGradient(128,200,0,128,200,190);r.addColorStop(0,'rgba(255,255,255,.18)');r.addColorStop(1,'rgba(255,255,255,0)');g.fillStyle=r;g.fillRect(0,0,256,256);
 if(cut){const m=document.createElement('canvas');m.width=m.height=256;const mx=m.getContext('2d');mx.drawImage(cut,0,0,256,256);
  mx.globalCompositeOperation='source-in';const v=Math.round(SUBJECT*255);mx.fillStyle=`rgb(${v},${v},${v})`;mx.fillRect(0,0,256,256);
  g.filter='blur(3px)';g.drawImage(m,0,0);g.filter='none';m.width=0}
 return c}

const load=src=>new Promise(ok=>{if(!src)return ok(null);const i=new Image();i.onload=()=>ok(i);i.onerror=()=>ok(null);i.src=src});
async function build(){const t=++token,photo=await load(wurl),cut=await load(cutRaw);
 if(t!==token||!photo||!gl)return;
 const s=Math.min(1,1024/Math.max(photo.width,photo.height)),c=document.createElement('canvas');
 c.width=Math.round(photo.width*s);c.height=Math.round(photo.height*s);c.getContext('2d').drawImage(photo,0,0,c.width,c.height);
 gl.pixelStorei(gl.UNPACK_ALIGNMENT,1);
 gl.activeTexture(gl.TEXTURE0);gl.texImage2D(gl.TEXTURE_2D,0,gl.RGB,gl.RGB,gl.UNSIGNED_SHORT_5_6_5,c);   // 16-bit: half the memory
 const d=depthMap(cut);gl.activeTexture(gl.TEXTURE1);gl.texImage2D(gl.TEXTURE_2D,0,gl.LUMINANCE,gl.LUMINANCE,gl.UNSIGNED_BYTE,d);
 box=[c.width,c.height];c.width=d.width=0;ready=true;lx=9;cv.style.display=''}

function setMotion(on){if(on===motion)return;motion=on;try{NB&&NB.setMotion&&NB.setMotion(on)}catch(e){}}
function shift(px,py){const v=px||py?`${px.toFixed(2)}px ${py.toFixed(2)}px`:'';$('#dl').style.translate=v;$('#dh').style.translate=v}
function off(){setMotion(false);if(key){key='';token++;ready=false;if(cv)cv.style.display='none';shift(0,0);wall.style.rotate=''}x=y=vx=vy=0}

function frame(now){
 const on=depthOn&&wurl&&wi>=WP.length;
 const hidden=document.hidden||os.dataset.s==='aod'||os.classList.contains('inapp')||wall.style.visibility==='hidden';
 if(!on||hidden){if(!on)off();else setMotion(false);last=0;setTimeout(()=>requestAnimationFrame(frame),250);return}
 requestAnimationFrame(frame);
 setMotion(true);
 if(!gl&&!dead&&!init()){dead=true;cv=gl=null}
 const k=wurl.length+':'+wurl.slice(-32)+'|'+cutRaw.length+':'+cutRaw.slice(-32);
 if(k!==key){key=k;ready=false;if(!dead)build()}
 let tx=0,ty=0;try{if(NB&&NB.tilt)[tx,ty]=NB.tilt().split(',').map(Number)}catch(e){}
 const dt=Math.min(.033,last?(now-last)/1000:.016);last=now;
 const K=140,D=2*Math.sqrt(K);   // critically damped spring: smooth, no overshoot
 vx+=(K*(tx-x)-D*vx)*dt;vy+=(K*(ty-y)-D*vy)*dt;x+=vx*dt;y+=vy*dt;
 if(dead){wall.style.rotate=`${-y} ${x} 0 ${Math.min(1,Math.hypot(x,y))*4}deg`;os.style.perspective='1200px';return}   // no WebGL: 3D tilt
 if(!ready)return;
 const q=Math.min(devicePixelRatio||1,1.25),W=wall.clientWidth,H=wall.clientHeight,w=Math.round(W*q),h=Math.round(H*q);
 if(cv.width!==w||cv.height!==h){cv.width=w;cv.height=h;lx=9}
 if(Math.abs(x-lx)<.002&&Math.abs(y-ly)<.002)return;   // still: draw nothing
 lx=x;ly=y;
 const ar=W/H,ia=box[0]/box[1],sx=ia>ar?ar/ia:1,sy=ia>ar?1:ia/ar;   // same crop as background-size:cover
 gl.viewport(0,0,w,h);gl.uniform2f(uScale,sx,sy);gl.uniform2f(uTilt,x,-y);gl.drawArrays(gl.TRIANGLES,0,3);
 const move=AMT*(SUBJECT-PIVOT);shift(x*move*W/sx,-y*move*H/sy)}   // the cut-out layer in front of the clock follows the subject
requestAnimationFrame(frame);
})();
