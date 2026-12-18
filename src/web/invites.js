/* Invite list and link copying, shared by the player page and the admin page. */
var Invite={
 copy:function(box,link,say){
  box.value=link;box.hidden=false;box.focus();box.select();
  /* navigator.clipboard only exists on https or localhost, so keep the older way as well */
  function old(){var ok=false;try{ok=document.execCommand('copy')}catch(e){}say(ok?'Link copied.':'Copy the selected link.')}
  if(navigator.clipboard&&window.isSecureContext)navigator.clipboard.writeText(link).then(function(){say('Link copied.')},old);else old();
 },
 rows:function(body,list,showMaker,linkFor,copy,remove){
  function el(tag,text,cls){var e=document.createElement(tag);if(text!==undefined)e.textContent=text;if(cls)e.className=cls;return e}
  body.textContent='';
  if(!list.length){var none=el('tr');none.appendChild(el('td','No invites yet.'));body.appendChild(none)}
  list.forEach(function(i){
   var tr=el('tr'),state=el('td'),act=el('td');
   tr.appendChild(el('td',i.code));
   if(showMaker)tr.appendChild(el('td',i.by));
   state.appendChild(el('span',i.status.toUpperCase(),'badge '+(i.status==='available'?'badge-active':i.status==='used'?'badge-admin':'badge-blocked')));
   if(i.usedBy)state.appendChild(el('span',' '+i.usedBy));
   tr.appendChild(state);
   tr.appendChild(el('td',i.expires?new Date(i.expires).toLocaleString():'Never'));
   if(i.status==='available'){var c=el('button','Copy link','btn');c.type='button';c.onclick=function(){copy(linkFor(i.code))};act.appendChild(c)}
   var r=el('button',i.status==='available'||i.status==='off'?'Revoke':'Remove','btn btn-danger');r.type='button';r.onclick=function(){remove(i.code)};act.appendChild(r);
   tr.appendChild(act);body.appendChild(tr);
  });
 }
};
