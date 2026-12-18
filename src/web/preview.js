/* 3D skin preview. Falls back to the flat images if it is switched off or WebGL is missing. */
var Preview=(function(){
 var loading=null,viewer=null,key='',still=window.matchMedia&&matchMedia('(prefers-reduced-motion: reduce)').matches;
 var rotate=!still,walk=!still;
 function library(){
  if(window.skinview3d)return Promise.resolve();
  if(!loading)loading=new Promise(function(ok,no){
   var s=document.createElement('script');s.src='skinview3d.js';s.onload=ok;s.onerror=function(){loading=null;s.remove();no()};document.head.appendChild(s);
  });
  return loading;
 }
 function blank(){var c=document.createElement('canvas');c.width=c.height=64;var g=c.getContext('2d');g.fillStyle='#777';g.fillRect(0,0,64,64);return c}
 function drop(){if(viewer){viewer.dispose();viewer=null}}
 function apply(){if(!viewer)return;viewer.autoRotate=rotate;viewer.animation.paused=!walk}
 function toggle(box,text,get,set){
  var b=document.createElement('button');b.type='button';b.className='btn';
  function label(){b.textContent=text+(get()?': on':': off')}
  b.onclick=function(){set(!get());label();apply()};label();box.appendChild(b);
 }
 /* box: empty element. flat: the plain images to hide while the 3D view works. */
 function show(box,flat,skin,cape,slim){
  var next=[skin,cape,slim].join('|');
  if(next===key&&viewer)return;
  key=next;drop();box.textContent='';box.hidden=true;
  flat.forEach(function(i){i.hidden=!i.getAttribute('src')});
  if(!skin&&!cape)return;
  library().then(function(){
   if(key!==next)return;
   drop();box.textContent='';box.hidden=false;
   var frame=document.createElement('div'),canvas=document.createElement('canvas'),row=document.createElement('div');
   frame.className='skin-viewer-3d';row.className='row';frame.appendChild(canvas);box.appendChild(frame);box.appendChild(row);
   try{
    viewer=new skinview3d.SkinViewer({canvas:canvas,width:Math.min(frame.clientWidth||300,360),height:320});
    if(skin)viewer.loadSkin(skin,{model:slim?'slim':'default'});else viewer.loadSkin(blank());
    if(cape)viewer.loadCape(cape);
    viewer.zoom=0.9;viewer.autoRotateSpeed=0.6;
    viewer.animation=new skinview3d.WalkingAnimation();viewer.animation.speed=0.7;
    apply();
    toggle(row,'Rotate',function(){return rotate},function(v){rotate=v});
    toggle(row,'Walk',function(){return walk},function(v){walk=v});
    flat.forEach(function(i){i.hidden=true});
   }catch(e){console.warn('3D preview unavailable',e);drop();box.hidden=true}
  }).catch(function(){});
 }
 /* Stops the animation; a later show() builds it again. */
 function hide(){key='';drop()}
 return {show:show,hide:hide};
})();
