'use strict';
const $=id=>document.getElementById(id);
let token='',conversation='',generation=0,report=null;
async function api(path,options={}){
  const headers=new Headers(options.headers||{});if(token)headers.set('Authorization','Bearer '+token);
  const response=await fetch(path,{...options,headers,cache:'no-store',credentials:'omit'});
  if(response.status===401){signedOut();throw Error('Sesja wygasła. Zaloguj się ponownie.');}
  if(!response.ok)throw Error('Żądanie odrzucone ('+response.status+').');return response;
}
function json(body){return {method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)};}
function showError(e){$('error').textContent=e.message;}
function signedOut(){token='';conversation='';generation++;$('app').hidden=true;$('login').hidden=false;$('logout').hidden=true;$('messages').replaceChildren();$('history').replaceChildren();$('diagnosticOutput').textContent='';report=null;$('report').hidden=true;}
function bubble(text,kind=''){const node=document.createElement('div');node.className='bubble '+kind;node.textContent=text;$('messages').append(node);node.scrollIntoView({block:'nearest'});return node;}
async function history(){const rows=await(await api('/api/v1/conversations')).json();$('history').replaceChildren();for(const row of rows){const b=document.createElement('button');b.textContent=row.title||'Rozmowa';b.onclick=()=>openConversation(row.id).catch(showError);$('history').append(b);}}
async function openConversation(id){conversation=id;$('messages').replaceChildren();for(const item of await(await api('/api/v1/conversations/'+encodeURIComponent(id)+'/messages')).json())bubble(item.content||'',String(item.role).toLowerCase()==='user'?'user':'');}
async function newChat(){const row=await(await api('/api/v1/conversations',json({}))).json();conversation=row.id;$('messages').replaceChildren();await history();}
$('loginForm').onsubmit=async e=>{e.preventDefault();try{const result=await(await api('/api/v1/auth/login',json({email:$('email').value,password:$('password').value}))).json();token=result.accessToken;$('password').value='';$('error').textContent='';$('login').hidden=true;$('app').hidden=false;$('logout').hidden=false;await history();const models=await(await api('/api/models')).json();$('model').textContent='Aktywny model: '+models.activeModel+' · zmiana modelu wymaga uprawnień administratora.';}catch(err){showError(err);}};
$('logout').onclick=async()=>{try{await api('/api/v1/auth/logout',json({}));signedOut();}catch(e){showError(e);}};
$('newChat').onclick=()=>newChat().catch(showError);
$('diagnostics').onclick=async()=>{try{report=await(await api('/api/v1/diagnostics/self')).json();$('diagnosticOutput').textContent=JSON.stringify(report,null,2);$('report').hidden=false;}catch(e){showError(e);}};
$('report').onclick=()=>{if(!report)return;const url=URL.createObjectURL(new Blob([JSON.stringify(report,null,2)],{type:'application/json'}));const a=document.createElement('a');a.href=url;a.download='jarvis-own-tests.json';a.click();setTimeout(()=>URL.revokeObjectURL(url),1000);};
$('chatForm').onsubmit=async e=>{
 e.preventDefault();$('send').disabled=true;const epoch=generation;
 try{
  if(!conversation)await newChat();const text=$('message').value;const attachments=[];
  if($('files').files.length){const workspace=await(await api('/api/v1/workspaces?conversationId='+encodeURIComponent(conversation),json({}))).json();const form=new FormData();for(const file of $('files').files)form.append('files',file);const uploaded=await(await api('/api/v1/workspaces/'+encodeURIComponent(workspace.workspaceId)+'/attachments?conversationId='+encodeURIComponent(conversation),{method:'POST',body:form})).json();for(const file of uploaded)attachments.push({workspaceId:file.workspaceId,attachmentId:file.attachmentId});}
  bubble(text,'user');$('message').value='';$('files').value='';const output=bubble('');
  const handoff=await(await api('/api/v1/chat/stream',json({conversationId:conversation,message:text,clientRequestTimestamp:new Date().toISOString(),attachments}))).json();
  const response=await api('/api/v1/chat/stream?token='+encodeURIComponent(handoff.token),{headers:{Accept:'text/event-stream'}});
  const reader=response.body.getReader(),decoder=new TextDecoder();let pending='';
  while(true){const {value,done}=await reader.read();if(epoch!==generation){await reader.cancel();break;}pending+=decoder.decode(value||new Uint8Array(),{stream:!done}).replace(/\r\n/g,'\n');let split;
   while((split=pending.indexOf('\n\n'))>=0){const block=pending.slice(0,split);pending=pending.slice(split+2);const data=block.split('\n').filter(l=>l.startsWith('data:')).map(l=>l.slice(5).trimStart()).join('\n');if(!data)continue;const event=JSON.parse(data);if(event.event==='ANSWER_TOKEN')output.textContent+=event.metadata?.text||'';if(event.event==='ERROR')throw Error('Core zgłosił błąd generowania.');}if(done)break;
  }await history();
 }catch(err){showError(err);}finally{$('send').disabled=false;}
};
fetch('/api/health',{cache:'no-store'}).then(r=>{$('status').textContent=r.ok?'Core online':'Core niedostępny';}).catch(()=>{$('status').textContent='Brak połączenia';});
