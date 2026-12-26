/* ---------- OriginOS-style home: stretchable icons (1x1, 2x1, 1x2, 2x2) and folders ---------- */
(()=>{
LS.size=LS.size||{};LS.folders=LS.folders||{};
const span=id=>LS.size[id]||[1,1];
let first='',downAt=null,handle=null;
addEventListener('pointerdown',e=>downAt=e.target,true);

/* --- grid with icons that cover several cells --- */
gridDim=()=>{const g=$('#grid'),gw=g.clientWidth,gh=g.clientHeight,t=g.querySelector('.app'),
 cols=+getComputedStyle(g).getPropertyValue('--cols')||4,reg=Math.min(gw,860),cw=reg/cols,th=t&&t.offsetHeight/(t._h||1)||90;
 return{gw,gh,cols,cw,th,ox:(gw-reg)/2,rows:Math.max(1,Math.floor((gh-4)/th))}};
function spot(d,x,y,used,w,h){let best=null,bd=1e12;
 for(let r=0;r<=d.rows-h;r++)for(let c=0;c<=d.cols-w;c++){const keys=[];for(let i=0;i<w;i++)for(let j=0;j<h;j++)keys.push((c+i)+','+(r+j));
  if(keys.some(k=>used.has(k)))continue;const X=d.ox+(c+w/2)*d.cw,Y=4+(r+h/2)*d.th,D=(X-x)**2+(Y-y)**2;if(D<bd){bd=D;best=[X,Y,keys]}}
 return best}
function shape(t,d){const[w,h]=span(idOf(t._a)),ic=t.firstChild,s=parseFloat(getComputedStyle(t).getPropertyValue('--is'))||t._is,big=w>1||h>1;
 t._w=w;t._h=h;t.style.width=w*d.cw+'px';t.style.height=big?h*d.th+'px':'';ic.classList.toggle('big',big);
 const is=t._is||(t._is=ic.offsetWidth&&!ic.style.width?ic.offsetWidth:s||64),W=is+(w-1)*d.cw,H=is+(h-1)*d.th;
 ic.style.width=big?W+'px':'';ic.style.height=big?H+'px':'';ic.style.borderRadius=big?is*.3+'px':'';ic.style.setProperty('--m',Math.min(W,H)+'px');
 if(t._a.fold)paintFolder(t,w,h,W,H,is)}
placeHome=()=>{const g=$('#grid'),ts=$$('#grid .app');if(!g.clientWidth||!g.clientHeight||!ts.length)return;
 let d=gridDim();if(d.gh<d.th*1.5)return;const used=new Set();let dirty=false;
 const rank=t=>idOf(t._a)===first?0:LS.pos[idOf(t._a)]?1:2;
 ts.sort((a,b)=>rank(a)-rank(b)).forEach(t=>{shape(t,d);const id=idOf(t._a),q=LS.pos[id],f=spot(d,q?q[0]*d.gw:0,q?q[1]*d.gh:0,used,t._w,t._h);
  if(!f){t.style.display='none';return}f[2].forEach(k=>used.add(k));
  if(!q||id===first){LS.pos[id]=[f[0]/d.gw,f[1]/d.gh];dirty=true}
  t.style.display='';t.style.left=(f[0]-t._w*d.cw/2)+'px';t.style.top=(f[1]-t._h*d.th/2)+'px'});
 if(dirty)saveLS();glassIcons()};
freeSpot=(cx,cy,skip)=>{const d=gridDim(),used=new Set();
 $$('#grid .app').forEach(t=>{if(idOf(t._a)===skip||t.style.display==='none')return;const c=Math.round((t.offsetLeft-d.ox)/d.cw),r=Math.round((t.offsetTop-4)/d.th);
  for(let i=0;i<(t._w||1);i++)for(let j=0;j<(t._h||1);j++)used.add((c+i)+','+(r+j))});
 const[w,h]=span(skip);return spot(d,cx,cy,used,w,h)||[cx,cy]};

/* --- stretch handle, shown on long-press --- */
function dropHandle(){if(handle){handle.remove();handle=null}}
const pick0=startPick;startPick=(t,e)=>{pick0(t,e);if(!pk||pk.src!=='home')return;
 const r=t.firstChild.getBoundingClientRect();handle=document.createElement('div');handle.className='rsz';handle.style.left=(r.right-18)+'px';handle.style.top=(r.bottom-18)+'px';$('#dragl').appendChild(handle);
 handle.addEventListener('pointerdown',ev=>{ev.stopPropagation();ev.preventDefault();stretch(t,ev)})};
const end0=endEdit;endEdit=()=>{dropHandle();end0()};
const move0=pkMove;pkMove=e=>{move0(e);if(pk&&pk.moved)dropHandle()};
function stretch(t,e){const id=idOf(t._a),ic=t.firstChild,d=gridDim(),is=t._is,W0=ic.offsetWidth,H0=ic.offsetHeight,x0=e.clientX,y0=e.clientY,h=handle;
 handle=null;endEdit();handle=h;$('#dragl').appendChild(h);h.setPointerCapture(e.pointerId);t.style.zIndex=5;ic.classList.add('big','live');
 let W=W0,H=H0;const clamp=(v,max)=>v<is?is-(is-v)*.2:v>max?max+(v-max)*.2:v;   /* rubber band past the limits */
 h.onpointermove=ev=>{ev.stopPropagation();W=clamp(W0+ev.clientX-x0,is+d.cw);H=clamp(H0+ev.clientY-y0,is+d.th);
  ic.style.width=W+'px';ic.style.height=H+'px';ic.style.borderRadius=is*.3+'px';ic.style.setProperty('--m',Math.min(W,H)+'px');
  const r=ic.getBoundingClientRect();h.style.left=(r.right-18)+'px';h.style.top=(r.bottom-18)+'px'};
 h.onpointerup=h.onpointercancel=ev=>{ev.stopPropagation();h.onpointermove=h.onpointerup=h.onpointercancel=null;
  const size=[W>is+d.cw*.4?2:1,H>is+d.th*.4?2:1],cells=$$('#grid .app').reduce((n,x)=>n+(x===t?size[0]*size[1]:(x._w||1)*(x._h||1)),0);
  if(cells<=d.cols*d.rows){mat();const c=Math.round((t.offsetLeft-d.ox)/d.cw),r=Math.round((t.offsetTop-4)/d.th);LS.size[id]=size;LS.pos[id]=[(d.ox+(c+size[0]/2)*d.cw)/d.gw,(4+(r+size[1]/2)*d.th)/d.gh];first=id;saveLS()}
  const to=span(id);ic.classList.remove('live');ic.style.width=is+(to[0]-1)*d.cw+'px';ic.style.height=is+(to[1]-1)*d.th+'px';dropHandle();
  setTimeout(()=>{const before=new Map($$('#grid .app').map(x=>[idOf(x._a),[x.offsetLeft,x.offsetTop]]));renderHome();first='';
   $$('#grid .app').forEach(x=>{const b=before.get(idOf(x._a));if(b&&(b[0]!==x.offsetLeft||b[1]!==x.offsetTop))x.animate([{translate:`${b[0]-x.offsetLeft}px ${b[1]-x.offsetTop}px`},{translate:'0px'}],{duration:320,easing:'cubic-bezier(.22,1,.36,1)'})})},260)}}

/* --- folders --- */
const members=fid=>(LS.folders[fid]||[]).filter(i=>REG.has(i)).map(i=>REG.get(i));
function register(){Object.keys(LS.folders).forEach(fid=>{const a=['Folder','#3a3a46','#16161c','',null,fid];a.fold=fid;if(members(fid).length)REG.set(fid,a)})}
function mini(a,size){const m=document.createElement('div');m.className='ic'+(a[7]?' full':'');m.style.setProperty('--is',size+'px');if(a[0]==='Calendar'&&!a[5]){m.classList.add('cal');m.innerHTML=`<u>${now().getDate()}</u>`}else m.innerHTML=a[3];return m}
function paintFolder(t,w,h,W,H,is){const ic=t.firstChild,list=members(t._a.fold);ic.textContent='';ic.classList.add('fold');
 const cluster=(apps,size)=>{const c=document.createElement('div');c.className='fc';c.style.width=c.style.height=size+'px';apps.slice(0,9).forEach(a=>c.appendChild(mini(a,Math.floor(size*.27))));return c};
 if(w===1&&h===1){ic.appendChild(cluster(list,is));return}
 const slots=w*h===4?4:3,size=Math.floor(Math.min(w>h?W/3:h>w?H/3:W/2,w>h?H:h>w?W:H/2)*.78),direct=list.length>slots?slots-1:list.length;
 ic.style.setProperty('--fc',w*h===4?'1fr 1fr':w>h?'1fr 1fr 1fr':'1fr');
 list.slice(0,direct).forEach(a=>{const b=mini(a,size);b.classList.add('fb');b._app=a;ic.appendChild(b)});
 if(list.length>direct)ic.appendChild(cluster(list.slice(direct),size))}
const tile0=tile;tile=(a,i,box)=>{const e=tile0(a,i,box);if(a.fold)e._open=()=>{const b=downAt&&downAt.closest&&downAt.closest('.fb');b&&e.contains(b)?openApp(b._app,b):openFolder(a.fold,e)};return e};

const ov=document.createElement('div');ov.id='fov';os.appendChild(ov);
['pointerdown','pointerup','pointermove','pointercancel'].forEach(n=>ov.addEventListener(n,e=>e.stopPropagation()));
const closeFolder=()=>ov.classList.remove('on');
function openFolder(fid,from,editing){ov.innerHTML=`<div class="fp"></div><button class="wb">${editing?'Done':'Remove apps'}</button>`;const box=ov.firstChild;
 members(fid).forEach((a,i)=>{const t=tile0(a,i,box);if(editing)t.classList.add('rm');t.onclick=ev=>{ev.stopPropagation();
   if(editing){takeOut(fid,idOf(a));LS.folders[fid]?openFolder(fid,from,true):closeFolder()}else{closeFolder();openApp(a,from.firstChild)}}});
 ov.lastChild.onclick=ev=>{ev.stopPropagation();openFolder(fid,$$('#grid .app').find(x=>x._a.fold===fid)||from,!editing)};ov.onclick=closeFolder;ov.classList.add('on')}
/* a folder left with one app turns back into that app */
function tidy(fid){const l=LS.folders[fid];if(!l||l.length>1)return;const at=LS.home.indexOf(fid);
 if(at>-1)LS.home.splice(at,1,...l);if(l[0]&&LS.pos[fid])LS.pos[l[0]]=LS.pos[fid];delete LS.folders[fid];delete LS.pos[fid];delete LS.size[fid]}
function takeOut(fid,id){mat();LS.folders[fid]=LS.folders[fid].filter(i=>i!==id);LS.home.push(id);delete LS.pos[id];tidy(fid);saveLS();render()}
const remove0=removeHome;removeHome=id=>{if(LS.folders[id]){mat();LS.home.push(...LS.folders[id]);delete LS.folders[id];delete LS.size[id]}remove0(id);render()};
/* drop one app on the middle of another (or on a folder) to group them */
const up0=pkUp;pkUp=()=>{const p=pk;
 if(p&&p.moved&&p.src!=='drawer'&&!p.a.fold){cancelAnimationFrame(p.raf);p.raf=0;
  const hit=!p.over&&$$('#grid .app').find(x=>{if(x===p.t||x.style.display==='none')return false;const r=x.firstChild.getBoundingClientRect();return Math.abs(p.px-(r.left+r.width/2))<r.width*.32&&Math.abs(p.py-(r.top+r.height/2))<r.height*.32});
  if(hit){mat();const to=idOf(hit._a),fid=hit._a.fold||'fold-'+Date.now();
   if(!hit._a.fold){LS.folders[fid]=[to];const at=LS.home.indexOf(to);at>-1?LS.home.splice(at,1,fid):LS.home.push(fid);LS.pos[fid]=LS.pos[to];if(LS.size[to])LS.size[fid]=LS.size[to];delete LS.pos[to];delete LS.size[to]}
   LS.folders[fid].push(p.id);LS.home=LS.home.filter(i=>i!==p.id);LS.dock=LS.dock.filter(i=>i!==p.id);delete LS.pos[p.id];delete LS.size[p.id];saveLS();endEdit();render();return}}
 up0()};
const render0=render;render=()=>{render0();register();renderHome()};
const back0=window.auraBack;window.auraBack=()=>ov.classList.contains('on')?closeFolder():back0();
const home0=window.auraHome;window.auraHome=()=>{closeFolder();home0()};
render();
})();
