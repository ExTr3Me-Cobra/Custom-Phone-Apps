'use strict';
const $ = id => document.getElementById(id);
const API_HEADERS = {'X-Local-AI-Studio': '1'};
const EFFORT_KEY = 'local-ai-studio-reasoning-mode';
const MODE_KEY = 'local-ai-studio-mode';
let mode = 'chat';
const histories = {chat: [], money: []};
const msgBox = m => $(m === 'money' ? 'messagesMoney' : 'messagesChat');
let txLimit = 25;
let busy = false;
let importing = false;
let controller = null;
let status = null;
let categoryOptions = [];

/* ---------- helpers ---------- */
function fmtMoney(cents){const n=Math.abs(Number(cents||0))/100;return (Number(cents||0)<0?'-':'')+'$'+n.toLocaleString('en-US',{minimumFractionDigits:2,maximumFractionDigits:2});}
function escapeHtml(s){return String(s??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));}
function toast(msg){const t=$('toast');t.textContent=msg;t.classList.remove('hidden');clearTimeout(toast._t);toast._t=setTimeout(()=>t.classList.add('hidden'),4200);}
function debounce(fn,ms){let t;return(...a)=>{clearTimeout(t);t=setTimeout(()=>fn(...a),ms);};}
async function api(url,options={}){
  options.headers=Object.assign({},API_HEADERS,options.headers||{});
  const r=await fetch(url,options);let data;
  try{data=await r.json();}catch(e){throw new Error('The local app returned an unreadable response.');}
  if(!r.ok||data.ok===false)throw new Error(data.error||('Request failed: '+r.status));
  return data;
}

/* ---------- markdown (escape first, then add a small safe subset of tags) ---------- */
function inlineMd(t){
  const codes=[];
  t=t.replace(/`([^`]+)`/g,(_,c)=>{codes.push(c);return '\u0000'+(codes.length-1)+'\u0000';});
  t=t.replace(/\*\*(.+?)\*\*/g,'<strong>$1</strong>')
     .replace(/(^|[\s(])\*(?!\s)(.+?)\*(?=[\s).,!?:;]|$)/g,'$1<em>$2</em>')
     .replace(/(^|[\s(])_(?!\s)(.+?)_(?=[\s).,!?:;]|$)/g,'$1<em>$2</em>');
  return t.replace(/\u0000(\d+)\u0000/g,(_,i)=>'<code>'+codes[+i]+'</code>');
}
function simpleMarkdown(input){
  const lines=escapeHtml(input).split('\n');const out=[];let i=0;
  const parseRow=l=>l.trim().replace(/^\|/,'').replace(/\|$/,'').split('|').map(x=>x.trim());
  while(i<lines.length){
    const line=lines[i];
    const fence=line.match(/^\s*`{3,4}\s*([\w+#.-]*)\s*$/);
    if(fence){const code=[];i++;while(i<lines.length&&!/^\s*`{3,4}\s*$/.test(lines[i])){code.push(lines[i]);i++;}i++;
      out.push(codeBlockHtml(fence[1],code.join('\n')));continue;}
    if(line.trim().startsWith('|')&&i+1<lines.length&&/^\s*\|?\s*:?-{2,}/.test(lines[i+1])){
      const headers=parseRow(line);i+=2;const rows=[];
      while(i<lines.length&&lines[i].trim().startsWith('|')){rows.push(parseRow(lines[i]));i++;}
      out.push('<table><thead><tr>'+headers.map(h=>'<th>'+inlineMd(h)+'</th>').join('')+'</tr></thead><tbody>'+
        rows.map(r=>'<tr>'+headers.map((_,j)=>'<td>'+inlineMd(r[j]||'')+'</td>').join('')+'</tr>').join('')+'</tbody></table>');continue;}
    const h=line.match(/^(#{1,4})\s+(.*)$/);
    if(h){const lv=Math.min(5,h[1].length+2);out.push(`<h${lv}>${inlineMd(h[2])}</h${lv}>`);i++;continue;}
    if(/^\s*([-*+]|\d+[.)])\s+/.test(line)){
      const ordered=/^\s*\d+[.)]\s+/.test(line);const items=[];
      while(i<lines.length&&/^\s*([-*+]|\d+[.)])\s+/.test(lines[i])){items.push(lines[i].replace(/^\s*([-*+]|\d+[.)])\s+/,''));i++;}
      const tag=ordered?'ol':'ul';out.push(`<${tag}>`+items.map(x=>'<li>'+inlineMd(x)+'</li>').join('')+`</${tag}>`);continue;}
    if(line.trim())out.push('<p>'+inlineMd(line)+'</p>');else out.push('<div style="height:5px"></div>');
    i++;
  }
  return out.join('');
}
/* ---------- code blocks: copy / save / run as artifact ---------- */
const EXT={powershell:'ps1',ps1:'ps1',ps:'ps1',pwsh:'ps1',python:'py',py:'py',javascript:'js',js:'js',typescript:'ts',ts:'ts',html:'html',htm:'html',svg:'svg',css:'css',json:'json',bash:'sh',sh:'sh',shell:'sh',bat:'bat',batch:'bat',cmd:'cmd',sql:'sql',csharp:'cs',cs:'cs',java:'java',c:'c',cpp:'cpp','c++':'cpp',go:'go',rust:'rs',rs:'rs',ruby:'rb',php:'php',xml:'xml',yaml:'yml',yml:'yml',markdown:'md',md:'md',ini:'ini',toml:'toml',csv:'csv',vbs:'vbs',reg:'reg'};
function codeBlockHtml(lang,codeEscaped){
  const l=(lang||'').toLowerCase();
  const looksHtml=/^\s*&lt;(!doctype html|html)/i.test(codeEscaped);
  const runnable=['html','htm','svg'].includes(l)||(!l&&looksHtml);
  return `<pre data-lang="${escapeHtml(l)}"><div class="codebar"><span>${escapeHtml(l||'code')}</span><span class="codebtns">`+
    (runnable?'<button class="runbtn" type="button">▶ Run</button>':'')+
    '<button class="savebtn" type="button">Save</button><button class="copybtn" type="button">Copy</button></span></div><code>'+codeEscaped+'</code></pre>';
}
function downloadText(name,text,type='text/plain'){
  const url=URL.createObjectURL(new Blob([text],{type}));const a=document.createElement('a');a.href=url;a.download=name;document.body.appendChild(a);a.click();a.remove();setTimeout(()=>URL.revokeObjectURL(url),5000);
}
function artifactHtml(pre){
  const code=pre.querySelector('code').textContent;
  if(pre.dataset.lang==='svg')return '<!doctype html><html><body style="margin:0;display:grid;place-items:center;min-height:100vh;background:#fff">'+code+'</body></html>';
  return code;
}
async function runArtifact(pre){
  let box=pre.nextElementSibling;
  if(!box||!box.classList.contains('artifact')){
    box=document.createElement('div');box.className='artifact';
    box.innerHTML='<div class="artbar"><span>Live preview · sandboxed: no internet, no access to your files or data</span><span><button type="button" class="artbig">Open full size</button><button type="button" class="artsave">Save .html</button><button type="button" class="artclose">Close</button></span></div><iframe sandbox="allow-scripts allow-modals allow-forms allow-pointer-lock allow-downloads" referrerpolicy="no-referrer" loading="lazy"></iframe>';
    pre.after(box);
  }
  try{const r=await api('/api/artifact',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({html:artifactHtml(pre)})});
    box.querySelector('iframe').src='/artifact/'+r.id;box.dataset.id=r.id;scrollChat(false);}
  catch(e){toast(e.message);}
}
document.addEventListener('click',e=>{
  const t=e.target;if(!(t instanceof HTMLElement))return;
  const pre=t.closest('pre');
  if(t.classList.contains('copybtn')&&pre){
    navigator.clipboard.writeText(pre.querySelector('code').textContent).then(()=>{t.textContent='Copied';setTimeout(()=>t.textContent='Copy',1500);}).catch(()=>toast('Copy failed'));
  }else if(t.classList.contains('savebtn')&&pre){
    const lang=pre.dataset.lang;const ext=EXT[lang]||'txt';
    const name=prompt('Save as (it goes to your Downloads folder):',(ext==='ps1'?'script':'code')+'.'+ext);
    if(name)downloadText(name,pre.querySelector('code').textContent);
  }else if(t.classList.contains('runbtn')&&pre){runArtifact(pre);}
  else if(t.classList.contains('artclose')){t.closest('.artifact').remove();}
  else if(t.classList.contains('artsave')){const p=t.closest('.artifact').previousElementSibling;const name=prompt('Save as (it goes to your Downloads folder):','artifact.html');if(name)downloadText(name,artifactHtml(p),'text/html');}
  else if(t.classList.contains('artbig')){const id=t.closest('.artifact').dataset.id;$('artFrame').src='/artifact/'+id;$('artModal').classList.remove('hidden');}
  else if(t.id==='artModalClose'||t.id==='artModal'){$('artModal').classList.add('hidden');$('artFrame').src='about:blank';}
});
document.addEventListener('keydown',e=>{if(e.key==='Escape'&&!$('artModal').classList.contains('hidden')){$('artModal').classList.add('hidden');$('artFrame').src='about:blank';}});

/* ---------- chat ---------- */
const chatIds={chat:null,money:null};
const chatNames={chat:null,money:null};
const CHATID_KEY='local-ai-studio-chat-id-';
function addBubble(role,content,error=false,box=msgBox(mode)){
  const el=document.createElement('div');el.className='bubble '+role+(error?' error':'');
  if(role==='assistant')el.innerHTML=simpleMarkdown(content);else el.innerHTML=escapeHtml(content).replace(/\n/g,'<br>');
  box.appendChild(el);scrollChat(true,box);return el;
}
function sendBtnHtml(word){return '<button class="sendto" type="button" title="Send this to another chat">↗ Send to chat</button>'+(word?'<button class="sendto wordbtn" type="button" title="Save this answer as a Word document">⤓ Word</button>':'');}
function addUserBubble(msg,box){
  const el=addBubble('user',msg.content,false,box);el._msg=msg;
  if(msg.attachments)el.insertAdjacentHTML('beforeend','<div class="attline">📎 '+escapeHtml(msg.attachments)+'</div>');
  (msg.previews||msg.images||[]).forEach(src=>{const img=document.createElement('img');img.className='thumb';img.src=src;el.appendChild(img);});
  if((msg.docs&&msg.docs.length)||(msg.images&&msg.images.length))el.insertAdjacentHTML('beforeend','<div>'+sendBtnHtml()+'</div>');
  return el;
}
function addAssistantBubble(msg,box){
  const el=addBubble('assistant','',false,box);el.innerHTML='';el._msg=msg;
  if(msg.tools)el.insertAdjacentHTML('beforeend','<div class="toolnotes">'+msg.tools.split('\n').map(t=>'<div>⚙ '+escapeHtml(t)+'</div>').join('')+'</div>');
  if(msg.thinking){const d=document.createElement('details');d.className='think';d.innerHTML='<summary>Thinking (click to view)</summary><div class="thinktext"></div>';d.querySelector('.thinktext').textContent=msg.thinking;el.appendChild(d);}
  const body=document.createElement('div');body.innerHTML=simpleMarkdown(msg.content||'');el.appendChild(body);
  if(msg.meta)el.insertAdjacentHTML('beforeend','<div class="effort-tag">'+escapeHtml(msg.meta)+' '+sendBtnHtml(true)+'</div>');
  return el;
}
function scrollChat(force,m=msgBox(mode)){if(force||m.scrollHeight-m.scrollTop-m.clientHeight<120)m.scrollTop=m.scrollHeight;}
const WELCOME={
  chat:"Hi! I'm your private AI assistant running on this PC. Nothing you type leaves this computer.\n\nAsk me about almost anything: explain concepts, write or debug code (including PowerShell), brainstorm, plan, summarize, or work through a problem. Attach pictures or documents with 📎. Ask for a web page, game, calculator or chart and press **▶ Run** to use it right here.\n\nThis chat never looks at your bank data. For that, switch to **Money** at the top.",
  money:"This is **Money** mode: your private money-management assistant.\n\nImport a bank CSV below, then ask things like *How much did I spend last month by category?* or *What are my top merchants this year?* Every figure comes from exact calculations on your local database, not from the AI's guesses.\n\nYou can also ask for help with budgets, saving or paying off debt."};
function welcome(m){msgBox(m).innerHTML='';addBubble('assistant',WELCOME[m],false,msgBox(m));}
async function saveChat(m){
  const msgs=histories[m].map(x=>{const o={role:x.role,content:x.content};for(const k of ['meta','attachments','thinking','tools','docs','images'])if(x[k])o[k]=x[k];return o;});
  try{const r=await api('/api/chats/save',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({id:chatIds[m],mode:m,messages:msgs})});
    chatIds[m]=r.id;chatNames[m]=r.title;showChatName();try{localStorage.setItem(CHATID_KEY+m,String(r.id));}catch(e){}}
  catch(e){toast('Could not save this chat: '+e.message);}
}
function showChatName(){$('chatName').textContent=chatNames[mode]||'New chat (saves after the first reply)';$('renameBtn').classList.toggle('hidden',!chatIds[mode]);}
async function renameChat(id,current){
  const t=prompt('Chat name (other chats find it by this name):',current||'');if(!t||!t.trim())return null;
  const r=await api('/api/chats/rename',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({id,title:t})});
  for(const m of ['chat','money'])if(chatIds[m]===id)chatNames[m]=r.title;showChatName();titleCache.at=0;return r.title;
}
function newChat(m){histories[m].length=0;chatIds[m]=null;chatNames[m]=null;if(m===mode)showChatName();try{localStorage.removeItem(CHATID_KEY+m);}catch(e){}welcome(m);}
async function openChat(m,id){
  const r=await api('/api/chats/'+id);
  histories[m].length=0;histories[m].push(...r.messages);chatIds[m]=r.id;chatNames[m]=r.title;if(m===mode)showChatName();try{localStorage.setItem(CHATID_KEY+m,String(r.id));}catch(e){}
  const box=msgBox(m);box.innerHTML='';
  r.messages.forEach(x=>x.role==='user'?addUserBubble(x,box):addAssistantBubble(x,box));
  scrollChat(true,box);
}
function setMode(m){
  mode=m==='money'?'money':'chat';
  document.body.className='mode-'+mode;
  document.querySelectorAll('.modetab').forEach(t=>t.classList.toggle('active',t.dataset.mode===mode));
  $('messagesChat').classList.toggle('hidden',mode!=='chat');$('messagesMoney').classList.toggle('hidden',mode!=='money');
  $('chatTitle').textContent=mode==='money'?'Money assistant':'Chat with your local AI';
  $('chatSub').textContent=mode==='money'?'Exact figures from your imported transactions · Budgeting help':'General-purpose chat · Pictures, documents and runnable artifacts · Your bank data is never used here';
  $('question').placeholder=mode==='money'?'Ask about your money… (Enter to send)':'Message your local AI… (Enter to send, Shift+Enter for a new line, 📎 or paste/drop to attach)';
  $('historyPanel').classList.add('hidden');closeMention();showChatName();
  try{localStorage.setItem(MODE_KEY,mode);}catch(e){}
  if(mode==='money')refresh();
  scrollChat(true);
}
document.querySelectorAll('.modetab').forEach(t=>t.addEventListener('click',()=>setMode(t.dataset.mode)));

/* ---------- history panel ---------- */
async function showHistory(){
  const p=$('historyPanel');
  if(!p.classList.contains('hidden')){p.classList.add('hidden');return;}
  p.classList.remove('hidden');p.innerHTML='<div class="mini">Loading…</div>';
  try{
    const r=await api('/api/chats?mode='+mode);
    p.innerHTML=(r.chats.length?r.chats.map(c=>`<div class="histrow${c.id===chatIds[mode]?' current':''}" data-id="${c.id}"><span class="histtitle">${escapeHtml(c.title)}</span><span class="histdate">${escapeHtml(c.updated_at.replace('T',' ').slice(0,16))}</span><button class="histren" type="button" title="Rename" data-id="${c.id}" data-title="${escapeHtml(c.title)}">✎</button><button class="histdel" type="button" title="Delete" data-id="${c.id}">✕</button></div>`).join(''):'<div class="mini">No saved chats yet. Chats save automatically after each reply.</div>')+
      (r.chats.length?'<button class="btn histclear" type="button">Delete all saved chats in this mode</button>':'');
  }catch(e){p.innerHTML='<div class="mini">'+escapeHtml(e.message)+'</div>';}
}
$('historyBtn').addEventListener('click',showHistory);
$('historyPanel').addEventListener('click',async e=>{
  const t=e.target;
  try{
    if(t.classList.contains('histren')){
      await renameChat(Number(t.dataset.id),t.dataset.title);$('historyPanel').classList.add('hidden');showHistory();return;
    }
    if(t.classList.contains('histdel')){
      if(!confirm('Delete this saved chat?'))return;
      await api('/api/chats/delete',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({id:Number(t.dataset.id)})});
      if(Number(t.dataset.id)===chatIds[mode])newChat(mode);
      $('historyPanel').classList.add('hidden');showHistory();return;
    }
    if(t.classList.contains('histclear')){
      if(!confirm('Delete ALL saved chats in this mode? This cannot be undone.'))return;
      await api('/api/chats/delete',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({all:true,mode})});
      newChat(mode);$('historyPanel').classList.add('hidden');return;
    }
    const row=t.closest('.histrow');
    if(row){if(busy){toast('Wait for the current reply to finish (or press Stop).');return;}await openChat(mode,Number(row.dataset.id));$('historyPanel').classList.add('hidden');}
  }catch(err){toast(err.message);}
});

/* ---------- attachments ---------- */
const pending={images:[],docs:[]};
function renderPending(){
  const el=$('attachList');
  const items=[...pending.images.map((x,i)=>`<span class="attchip"><img src="${x.dataUrl}" alt="">${escapeHtml(x.name)}<button type="button" data-kind="images" data-i="${i}">✕</button></span>`),
    ...pending.docs.map((x,i)=>`<span class="attchip">📄 ${escapeHtml(x.name)} <small>${x.text.length.toLocaleString()} chars</small><button type="button" data-kind="docs" data-i="${i}">✕</button></span>`)];
  el.innerHTML=items.join('');el.classList.toggle('hidden',!items.length);
}
$('attachList').addEventListener('click',e=>{const b=e.target.closest('button');if(!b)return;pending[b.dataset.kind].splice(Number(b.dataset.i),1);renderPending();});
async function shrinkImage(file){
  const bmp=await createImageBitmap(file);const max=1568;const k=Math.min(1,max/Math.max(bmp.width,bmp.height));
  const c=document.createElement('canvas');c.width=Math.round(bmp.width*k);c.height=Math.round(bmp.height*k);
  const g=c.getContext('2d');g.fillStyle='#fff';g.fillRect(0,0,c.width,c.height);g.drawImage(bmp,0,0,c.width,c.height);
  return c.toDataURL('image/jpeg',0.88);
}
async function addFiles(files){
  for(const f of files){
    try{
      if(f.type.startsWith('image/')){
        if(pending.images.length>=4){toast('Up to 4 pictures per message.');continue;}
        pending.images.push({name:f.name||'pasted image',dataUrl:await shrinkImage(f)});
      }else{
        if(f.size>20*1024*1024){toast(f.name+' is larger than 20 MB.');continue;}
        const r=await api('/api/extract?filename='+encodeURIComponent(f.name),{method:'POST',headers:{'Content-Type':'application/octet-stream'},body:await f.arrayBuffer()});
        pending.docs.push({name:r.name,text:r.text});
        if(r.chars>=400000)toast(f.name+' was cut to the first 400,000 characters.');
      }
    }catch(e){toast((f.name||'File')+': '+e.message);}
  }
  renderPending();
}
$('attachBtn').addEventListener('click',()=>$('attachFile').click());
$('attachFile').addEventListener('change',async()=>{await addFiles([...$('attachFile').files]);$('attachFile').value='';});
$('question').addEventListener('paste',e=>{const files=[...(e.clipboardData?.files||[])];if(files.length){e.preventDefault();addFiles(files);}});
const chatPanel=document.querySelector('.chatbox');
chatPanel.addEventListener('dragover',e=>{if(mode==='chat'){e.preventDefault();chatPanel.classList.add('dragging');}});
chatPanel.addEventListener('dragleave',()=>chatPanel.classList.remove('dragging'));
chatPanel.addEventListener('drop',e=>{chatPanel.classList.remove('dragging');if(mode!=='chat')return;e.preventDefault();addFiles([...e.dataTransfer.files]);});

/* ---------- send to another chat ---------- */
const titleCache={at:0,mode:null,list:[]};
async function chatTitles(){
  if(titleCache.mode!==mode||Date.now()-titleCache.at>10000){
    const r=await api('/api/chats?mode='+mode);titleCache.list=r.chats;titleCache.at=Date.now();titleCache.mode=mode;}
  return titleCache.list.filter(c=>c.id!==chatIds[mode]);
}
let sendPayload=null;
async function openSendPicker(msg){
  sendPayload={content:msg.content||'',docs:msg.docs||[],images:msg.images||[]};
  const list=await chatTitles();
  $('sendList').innerHTML=list.length?list.map(c=>`<button type="button" class="sendrow" data-id="${c.id}">${escapeHtml(c.title)}</button>`).join(''):'<div class="mini">No other saved chats yet. Type a name below to create one.</div>';
  $('sendNew').value='';$('sendModal').classList.remove('hidden');
}
async function doSend(body){
  try{const r=await api('/api/chats/send',{method:'POST',headers:{'Content-Type':'application/json'},
      body:JSON.stringify(Object.assign({mode,content:sendPayload.content,docs:sendPayload.docs,images:sendPayload.images,source_id:chatIds[mode]},body))});
    toast((r.created?'Created chat "':'Sent to "')+r.title+'"');titleCache.at=0;$('sendModal').classList.add('hidden');}
  catch(e){toast(e.message);}
}
async function saveWord(msg){
  const first=(msg.content.match(/^#+\s+(.+)$/m)||[])[1]||chatNames[mode]||'document';
  const r=await fetch('/api/export/docx',{method:'POST',headers:Object.assign({'Content-Type':'application/json'},API_HEADERS),body:JSON.stringify({markdown:msg.content,title:first.replace(/[*`#]/g,'').slice(0,60)})});
  if(!r.ok){toast('Could not make the Word file.');return;}
  const blob=await r.blob();const url=URL.createObjectURL(blob);const a=document.createElement('a');a.href=url;
  a.download=(first.replace(/[^A-Za-z0-9 _.-]+/g,'').trim().slice(0,60)||'document')+'.docx';document.body.appendChild(a);a.click();a.remove();setTimeout(()=>URL.revokeObjectURL(url),5000);
  toast('Saved to your Downloads folder');
}
document.addEventListener('click',e=>{const w=e.target.closest&&e.target.closest('.wordbtn');if(w){const bub=w.closest('.bubble');if(bub&&bub._msg)saveWord(bub._msg).catch(err=>toast(err.message));return;}});
document.addEventListener('click',e=>{const b=e.target.closest&&e.target.closest('.sendto:not(.wordbtn)');if(!b)return;const bub=b.closest('.bubble');if(bub&&bub._msg)openSendPicker(bub._msg).catch(err=>toast(err.message));});
$('sendList').addEventListener('click',e=>{const b=e.target.closest('.sendrow');if(b)doSend({target_id:Number(b.dataset.id)});});
$('sendNewBtn').addEventListener('click',()=>{const t=$('sendNew').value.trim();if(!t){toast('Type a name for the new chat.');return;}doSend({new_title:t});});
$('sendCancel').addEventListener('click',()=>$('sendModal').classList.add('hidden'));
$('renameBtn').addEventListener('click',()=>{if(chatIds[mode])renameChat(chatIds[mode],chatNames[mode]).catch(e=>toast(e.message));});

/* ---------- @ mentions: type @ to pull another chat in as context ---------- */
let mention={open:false,items:[],sel:0,start:0};
function closeMention(){mention.open=false;$('mentionBox').classList.add('hidden');}
async function updateMention(){
  const ta=$('question');const before=ta.value.slice(0,ta.selectionStart);const m=before.match(/(^|\s)@([^@\[\]\n]{0,40})$/);
  if(!m){closeMention();return;}
  let list;try{list=await chatTitles();}catch(e){closeMention();return;}
  const q=m[2].toLowerCase();const items=list.filter(c=>c.title.toLowerCase().includes(q)).slice(0,8);
  if(!items.length){closeMention();return;}
  mention={open:true,items,sel:0,start:before.length-m[2].length-1};
  $('mentionBox').innerHTML='<div class="mini">Include a saved chat as context:</div>'+items.map((c,i)=>`<div class="mentionrow${i===0?' sel':''}" data-i="${i}">${escapeHtml(c.title)}</div>`).join('');
  $('mentionBox').classList.remove('hidden');
}
function pickMention(i){
  const ta=$('question');const c=mention.items[i];if(!c)return;
  const after=ta.value.slice(ta.selectionStart);const ins='@['+c.title.replace(/[\[\]]/g,'')+'] ';
  ta.value=ta.value.slice(0,mention.start)+ins+after;const pos=mention.start+ins.length;ta.setSelectionRange(pos,pos);ta.focus();closeMention();
}
$('question').addEventListener('input',()=>{updateMention();});
$('mentionBox').addEventListener('mousedown',e=>{const r=e.target.closest('.mentionrow');if(r){e.preventDefault();pickMention(Number(r.dataset.i));}});
$('question').addEventListener('keydown',e=>{
  if(!mention.open)return;
  if(e.key==='ArrowDown'||e.key==='ArrowUp'){e.preventDefault();e.stopImmediatePropagation();mention.sel=(mention.sel+(e.key==='ArrowDown'?1:mention.items.length-1))%mention.items.length;
    document.querySelectorAll('.mentionrow').forEach((r,i)=>r.classList.toggle('sel',i===mention.sel));}
  else if(e.key==='Enter'||e.key==='Tab'){e.preventDefault();e.stopImmediatePropagation();pickMention(mention.sel);}
  else if(e.key==='Escape'){closeMention();}
},true);
$('question').addEventListener('blur',()=>setTimeout(closeMention,150));

/* ---------- send ---------- */
function setBusy(v){
  busy=v;const b=$('sendBtn');
  b.classList.toggle('stop',v);b.textContent=v?'■':'➤';b.title=v?'Stop generating':'Send';
  $('importBtn').disabled=importing||!$('csvFile').files.length;
}
function updateEffortHint(){
  const m=$('reasoningMode').value;
  const hints={auto:'Picks Off, Low, Medium or XHigh for each message.',off:'No deliberate reasoning: fastest replies.',low:'Light reasoning for straightforward questions.',medium:'Balanced reasoning for analysis and multi-step tasks.',xhigh:'Maximum reasoning for hard problems. Can take many minutes; 16K+ context recommended.'};
  let h=hints[m]||hints.auto;
  if(status){const tv=status.thinking_values||[];if(tv.length&&!tv.some(v=>typeof v==='string'))h+=' (This model only has thinking on/off: Low/Medium/XHigh all mean "on".)';}
  $('effortHint').textContent=h;
}
async function sendQuestion(text){
  if(busy){if(controller)controller.abort();return;}
  const m=mode,box=msgBox(m),hist=histories[m];
  const question=(text??$('question').value).trim();
  const imgs=m==='chat'?pending.images.splice(0):[];const docs=m==='chat'?pending.docs.splice(0):[];renderPending();
  if(!question&&!imgs.length&&!docs.length)return;
  $('historyPanel').classList.add('hidden');
  const names=[...docs.map(d=>d.name),...imgs.map(i=>i.name)].join(', ');
  const userMsg={role:'user',content:question||'Please look at the attached file(s).'};if(names)userMsg.attachments=names;if(docs.length)userMsg.docs=docs.map(d=>({name:d.name,text:d.text}));if(imgs.length)userMsg.images=imgs.map(i=>i.dataUrl);
  addUserBubble(userMsg,box);
  $('question').value='';setBusy(true);
  const bubble=addBubble('assistant','',false,box);bubble.innerHTML='<span class="spinner"></span> Loading the model… (the first message after starting can take a minute)';
  let thinking='',content='',replaced=null,meta=null,done=null,errorMsg=null,thinkEl=null,bodyEl=null,failed=false,toolEl=null;const tools=[];const started=Date.now();
  const render=()=>{
    if(failed)return;
    if(!bodyEl){bubble.innerHTML='';bodyEl=document.createElement('div');bubble.appendChild(bodyEl);}
    if(tools.length){if(!toolEl){toolEl=document.createElement('div');toolEl.className='toolnotes';bubble.insertBefore(toolEl,bubble.firstChild);}
      toolEl.innerHTML=tools.map(t=>'<div>⚙ '+escapeHtml(t)+'</div>').join('');}
    if(thinking&&!thinkEl){thinkEl=document.createElement('details');thinkEl.className='think';thinkEl.innerHTML='<summary>Thinking…</summary><div class="thinktext"></div>';bubble.insertBefore(thinkEl,bodyEl);}
    if(thinkEl){thinkEl.querySelector('.thinktext').textContent=thinking;
      const secs=Math.round((Date.now()-started)/1000);thinkEl.querySelector('summary').textContent=(content||replaced||done)?`Thought for ${secs}s (click to view)`:`Thinking… ${secs}s`;}
    bodyEl.innerHTML=simpleMarkdown(replaced??content)+(!content&&!replaced&&!done&&!thinking?'<span class="spinner"></span>':'');
    scrollChat(false,box);
  };
  // What the model sees later in the conversation: the text plus a note about attachments (not the file contents again).
  const fence=t=>t.includes('```')?'````':'```';
  const lastPics=[...hist].reverse().find(x=>x.role==='user'&&x.images&&x.images.length);
  const histForModel=hist.map(x=>{let c=x.content;
    if(x.docs&&x.docs.length)c=x.docs.map(d=>`Attached file: ${d.name}\n${fence(d.text)}\n${d.text}\n${fence(d.text)}`).join('\n\n')+'\n\n'+c;
    else if(x.attachments)c+='\n\n[Attached earlier: '+x.attachments+']';
    const o={role:x.role,content:c};if(x===lastPics)o.images=x.images;return o;});
  controller=new AbortController();
  try{
    const r=await fetch('/api/chat',{method:'POST',signal:controller.signal,headers:Object.assign({'Content-Type':'application/json'},API_HEADERS),
      body:JSON.stringify({message:question,history:histForModel,mode:m,reasoning_mode:$('reasoningMode').value,images:imgs.map(i=>i.dataUrl),documents:docs,chat_id:chatIds[m]})});
    if(!r.ok){let d={};try{d=await r.json();}catch(e){}throw new Error(d.error||('Request failed: '+r.status));}
    const reader=r.body.getReader();const dec=new TextDecoder();let buf='';let pendingFrame=false;
    const schedule=()=>{if(!pendingFrame){pendingFrame=true;requestAnimationFrame(()=>{pendingFrame=false;render();});}};
    for(;;){
      const {value,done:eof}=await reader.read();if(eof)break;
      buf+=dec.decode(value,{stream:true});let nl;
      while((nl=buf.indexOf('\n'))>=0){
        const line=buf.slice(0,nl);buf=buf.slice(nl+1);if(!line.trim())continue;
        const ev=JSON.parse(line);
        if(ev.type==='meta')meta=ev;
        else if(ev.type==='thinking')thinking+=ev.text;
        else if(ev.type==='content')content+=ev.text;
        else if(ev.type==='replace')replaced=ev.text;
        else if(ev.type==='error')errorMsg=ev.error;
        else if(ev.type==='done')done=ev;
        else if(ev.type==='tool'){tools.push(ev.text);if(ev.sent_to){toast(ev.text);titleCache.at=0;}}
        schedule();
      }
    }
    if(errorMsg)throw new Error(errorMsg);
    render();
    const answer=replaced??content;
    const bits=[];
    if(meta)bits.push(meta.model);
    bits.push('Reasoning: '+((done&&done.reasoning_label)||(meta&&meta.reasoning_label)||'Automatic'));
    if(done&&done.stats&&done.stats.tokens_per_second)bits.push(done.stats.tokens_per_second+' tokens/s');
    if(done&&done.source&&done.source!=='model')bits.push('Source: '+done.source);
    const metaText=bits.join(' · ');
    let tag=escapeHtml(metaText);
    if(done&&done.truncated)tag+='<br>⚠ The reply hit its length limit. Pick a larger context (top right) or a lower reasoning effort.';
    bubble.insertAdjacentHTML('beforeend','<div class="effort-tag">'+tag+' '+sendBtnHtml(true)+'</div>');
    const aMsg={role:'assistant',content:answer||'',meta:metaText,thinking:thinking.slice(0,20000)};if(tools.length)aMsg.tools=tools.join('\n');
    bubble._msg=aMsg;hist.push(userMsg,aMsg);
    saveChat(m);
  }catch(e){
    if(e.name==='AbortError'){
      render();bubble.insertAdjacentHTML('beforeend','<div class="effort-tag">Stopped.</div>');
      const partial=replaced??content;if(partial){hist.push(userMsg,{role:'assistant',content:partial,meta:'Stopped'});saveChat(m);}
    }else{failed=true;bubble.classList.add('error');bubble.textContent=e.message;
      if(m==='chat'&&(imgs.length||docs.length)){pending.images.push(...imgs);pending.docs.push(...docs);renderPending();toast('Your attachments are still attached; fix the problem and send again.');}}
  }finally{controller=null;setBusy(false);scrollChat(false,box);}
}

/* ---------- models / status ---------- */
const CTX_LABEL=n=>(n/1024)+'K context';
function renderStatus(){
  const s=status;if(!s)return;
  const active=s.models.find(m=>m.id===s.active);
  const sel=$('modelSelect');
  if(sel.dataset.sig!==JSON.stringify(s.models.map(m=>[m.id,m.installed]))){
    sel.innerHTML=s.models.map(m=>`<option value="${escapeHtml(m.id)}">${escapeHtml(m.label)} · ${escapeHtml(m.short)}${m.installed?'':' (not downloaded)'}</option>`).join('');
    sel.dataset.sig=JSON.stringify(s.models.map(m=>[m.id,m.installed]));
  }
  sel.value=s.active;
  const ctx=$('ctxSelect');
  if(!ctx.options.length)ctx.innerHTML=s.allowed_ctx.map(n=>`<option value="${n}">${CTX_LABEL(n)}</option>`).join('');
  ctx.value=String(active.num_ctx);
  const pull=active.pull;const pb=$('pullBtn');
  if(!active.installed&&s.connected){
    pb.classList.remove('hidden');
    if(pull&&pull.state==='running'){pb.disabled=true;pb.textContent=pull.total?`Downloading ${Math.floor(100*pull.completed/pull.total)}%`:'Downloading…';}
    else{pb.disabled=false;pb.textContent=pull&&pull.state==='error'?'Retry download':`Download (${active.size_gb} GB)`;}
  }else pb.classList.add('hidden');
  let note=active.description;
  if(pull&&pull.state==='error'&&!active.installed)note+=' Download error: '+pull.error;
  $('modelNote').textContent=note;
  const ld=(s.loaded||[])[0];
  $('modelLine').textContent=`Model: ${active.label} (${active.tag}) · ${CTX_LABEL(active.num_ctx)}`+(ld?` · ${ld.gpu_percent}% GPU / ${ld.cpu_percent}% CPU`:'')+' · Runs on this PC · No cloud AI';
  let text,ok=false;
  if(!s.connected)text=s.ollama_start==='starting'?'Starting Ollama…':(s.ollama_start==='missing'?'Ollama not installed: run INSTALL.bat':'Local AI not running');
  else if(!s.model_ready)text=(pull&&pull.state==='running')?'Downloading model…':'Model not downloaded';
  else{text='Local AI ready';ok=true;}
  $('ollamaDot').className='dot'+(ok?' ok':'');$('ollamaText').textContent=text;
  const loaded=(s.loaded||[])[0];
  $('splitText').textContent=loaded?`${loaded.name}: ${loaded.gpu_percent}% GPU / ${loaded.cpu_percent}% CPU (${loaded.size_gb} GB)`:'Model not loaded yet (send a message)';
  const w=$('warnBar');if(s.warning){w.textContent='⚠ '+s.warning;w.classList.remove('hidden');}else w.classList.add('hidden');
  $('foot').textContent=`LOCAL AI STUDIO ${s.version} · Runs locally on this computer`;
  updateEffortHint();
}
async function loadStatus(){try{status=await api('/api/status');renderStatus();}catch(e){$('ollamaText').textContent='App connection issue';$('ollamaDot').className='dot';}}
$('modelSelect').addEventListener('change',async e=>{
  try{status=await api('/api/model',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({id:e.target.value})});renderStatus();
    const m=status.models.find(x=>x.id===status.active);toast(m.installed?`Switched to ${m.label}. It loads in the background.`:`${m.label} isn't downloaded yet. Click Download.`);}
  catch(err){toast(err.message);loadStatus();}
});
$('ctxSelect').addEventListener('change',async e=>{
  try{status=await api('/api/settings',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({num_ctx:Number(e.target.value)})});renderStatus();toast('Context size saved. The model reloads on your next message.');}
  catch(err){toast(err.message);loadStatus();}
});
$('pullBtn').addEventListener('click',async()=>{
  const m=status&&status.models.find(x=>x.id===status.active);if(!m)return;
  if(!confirm(`Download ${m.label} (about ${m.size_gb} GB) from the Ollama model library? This is the only time the app uses the internet.`))return;
  try{status=await api('/api/pull',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({id:m.id})});renderStatus();}catch(err){toast(err.message);}
});

/* ---------- finance ---------- */
async function refresh(){
  try{
    const data=await api('/api/stats');const s=data.summary;categoryOptions=data.category_options||[];
    $('statCount').textContent=Number(s.count).toLocaleString();$('statIncome').textContent=fmtMoney(s.income_cents);$('statSpending').textContent=fmtMoney(s.spending_cents);$('statNet').textContent=fmtMoney(s.net_cents);
    $('dateRange').textContent=s.first_date?`History: ${s.first_date} through ${s.last_date} · ${data.imports} import${data.imports===1?'':'s'}`:'No financial data imported yet. Chat works without importing anything.';
    $('undoImportBtn').classList.toggle('hidden',!data.imports);
    const cats=data.categories.filter(c=>c.spend>0).slice(0,8);const max=Math.max(1,...cats.map(c=>c.spend));
    $('categoryBars').innerHTML=cats.length?cats.map(c=>`<div class="barrow"><span class="barname" title="${escapeHtml(c.category)}">${escapeHtml(c.category)}</span><div class="bartrack"><div class="barfill" data-w="${Math.max(2,c.spend/max*100)}"></div></div><span class="barval">${fmtMoney(c.spend)}</span></div>`).join(''):'<div class="empty">No spending categories to display yet.</div>';
    document.querySelectorAll('.barfill[data-w]').forEach(el=>{el.style.width=el.dataset.w+'%';});
    const all=data.categories.map(c=>c.category);const selected=$('catFilter').value;
    $('catFilter').innerHTML='<option value="">All categories</option>'+all.map(c=>`<option value="${escapeHtml(c)}">${escapeHtml(c)}</option>`).join('');$('catFilter').value=selected;
    categoryOptions=[...new Set([...categoryOptions,...all])];
    await loadTransactions();
  }catch(e){toast('Could not load financial data: '+e.message);}
}
async function loadTransactions(){
  const q=new URLSearchParams({limit:String(txLimit)});
  if($('txSearch').value.trim())q.set('q',$('txSearch').value.trim());
  if($('catFilter').value)q.set('category',$('catFilter').value);
  try{
    const data=await api('/api/transactions?'+q.toString());
    $('txTotal').textContent=`${data.total.toLocaleString()} found`;$('txCountLabel').textContent=`Showing ${data.rows.length} of ${data.total.toLocaleString()}`;
    $('txRows').innerHTML=data.rows.length?data.rows.map(r=>{
      const opts=[...new Set([...categoryOptions,r.category])];
      return `<tr><td class="muted" style="white-space:nowrap">${escapeHtml(r.txn_date)}</td><td><div style="max-width:220px;white-space:normal">${escapeHtml(r.description)}</div></td><td><select class="cat-select" data-id="${Number(r.id)}">${opts.map(c=>`<option ${c===r.category?'selected':''} value="${escapeHtml(c)}">${escapeHtml(c)}</option>`).join('')}</select></td><td class="amount ${r.amount_cents<0?'expense':'income'}">${fmtMoney(r.amount_cents)}</td></tr>`;}).join(''):'<tr><td colspan="4" class="empty">No matching transactions.</td></tr>';
  }catch(e){$('txRows').innerHTML='<tr><td colspan="4" class="empty">Could not load transactions.</td></tr>';}
}
$('txRows').addEventListener('change',async e=>{
  const sel=e.target;if(!sel.classList.contains('cat-select'))return;
  try{const r=await api('/api/category',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({id:Number(sel.dataset.id),category:sel.value})});
    toast(r.updated>1?`Category updated on ${r.updated} transactions from this merchant.`:'Category updated.');refresh();}catch(err){toast(err.message);}
});
$('chooseFile').addEventListener('click',()=>$('csvFile').click());
$('csvFile').addEventListener('change',()=>{$('fileName').textContent=$('csvFile').files.length?$('csvFile').files[0].name:'No file selected';$('importBtn').disabled=importing||!$('csvFile').files.length;});
$('importBtn').addEventListener('click',async()=>{
  const file=$('csvFile').files[0];if(!file)return;
  if(file.size>50*1024*1024){toast('That file is larger than 50 MB.');return;}
  importing=true;$('importBtn').disabled=true;$('importResult').classList.remove('hidden');$('importResult').innerHTML='<span class="spinner"></span> Reading and importing your CSV locally…';
  try{
    const q=new URLSearchParams({filename:file.name,positive_is_expense:$('positiveExpense').checked?'true':'false',date_order:$('dateOrder').value});
    const data=await api('/api/import?'+q.toString(),{method:'POST',headers:{'Content-Type':'text/csv'},body:await file.arrayBuffer()});const r=data.result;const d=r.detected;
    const amountCols=d.amount||[d.debit,d.credit].filter(Boolean).join(' / ');
    $('importResult').innerHTML=`<b>Import complete: ${escapeHtml(r.filename)}</b><br>Added: <b>${r.rows_added.toLocaleString()}</b> · Duplicates skipped: <b>${r.rows_duplicate.toLocaleString()}</b> · Rows skipped (no valid date/amount): <b>${r.rows_skipped.toLocaleString()}</b><br>Columns used: date = ${escapeHtml(d.date)}, description = ${escapeHtml(d.description)}, amount = ${escapeHtml(amountCols)}${d.type?', type = '+escapeHtml(d.type):''} · Dates read as ${escapeHtml(r.date_order)}.`;
    $('csvFile').value='';$('fileName').textContent='No file selected';toast('Banking history imported.');await refresh();
  }catch(e){$('importResult').textContent=e.message;toast('Import did not complete.');}
  finally{importing=false;$('importBtn').disabled=!$('csvFile').files.length;}
});
$('undoImportBtn').addEventListener('click',async()=>{if(!confirm('Remove the transactions added by the most recent CSV import? Older imports are not affected.'))return;
  try{const r=await api('/api/undo-import',{method:'POST'});toast(`Removed ${r.rows_removed} rows from ${r.filename}.`);$('importResult').classList.add('hidden');await refresh();}catch(e){toast(e.message);}});
$('refreshBtn').addEventListener('click',()=>{refresh();loadStatus();});
$('loadMore').addEventListener('click',()=>{txLimit=txLimit>=500?25:Math.min(500,txLimit+50);$('loadMore').textContent=txLimit>=500?'Show fewer':'View more';loadTransactions();});
$('txSearch').addEventListener('input',debounce(()=>{txLimit=25;loadTransactions();},250));
$('catFilter').addEventListener('change',()=>{txLimit=25;loadTransactions();});

/* ---------- wiring ---------- */
$('clearChat').addEventListener('click',()=>{if(busy&&controller)controller.abort();newChat(mode);$('historyPanel').classList.add('hidden');});
$('sendBtn').addEventListener('click',()=>sendQuestion());
$('question').addEventListener('keydown',e=>{if(e.key==='Enter'&&!e.shiftKey&&!e.isComposing){e.preventDefault();if(!busy)sendQuestion();}});
document.querySelectorAll('.chip').forEach(chip=>chip.addEventListener('click',()=>{if(!busy)sendQuestion(chip.dataset.prompt);}));
try{const saved=localStorage.getItem(EFFORT_KEY);if(['auto','off','low','medium','xhigh'].includes(saved))$('reasoningMode').value=saved;}catch(e){}
$('reasoningMode').addEventListener('change',()=>{try{localStorage.setItem(EFFORT_KEY,$('reasoningMode').value);}catch(e){}updateEffortHint();});
(async()=>{
  for(const m of ['chat','money']){
    welcome(m);
    let id=null;try{id=Number(localStorage.getItem(CHATID_KEY+m))||null;}catch(e){}
    if(id){try{await openChat(m,id);}catch(e){newChat(m);}}
  }
})();
let savedMode='chat';try{savedMode=localStorage.getItem(MODE_KEY)||'chat';}catch(e){}
setMode(savedMode);
updateEffortHint();loadStatus();refresh();
setInterval(loadStatus,5000);
