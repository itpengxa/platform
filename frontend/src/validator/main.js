/**
 * GEO API 调试器（/geo-validator.html）交互脚本。
 *
 * 来源：原 platform-bootstrap/static/geo-validator.html 内联经典脚本，迁移到独立前端工程后
 * 作为 ES module 由 Vite 打包/压缩；HTML 中仍保留内联事件属性，文件末尾显式挂载 window 函数。
 */
import './validator.css';

const TAG_COLORS={COUNTRY:'#58a6ff',PROVINCE:'#3fb950',STATE:'#3fb950',CITY:'#d29922',DISTRICT:'#db6d28',WARD:'#f85149'};
const LEVEL_NAMES=['国家','省/州','城市','区/县','街道/镇','6','7','8'];
const TOKEN_STORAGE_KEY='platform_geo_x_platform_token';
let countryMeta={};let currentTab='response';let lastPathData=null;
let lastCountryIso='';let lastTreeRootId=null;

function getBase(){return ''}
function getLang(){return document.getElementById('langSelect').value}
function getToken(){
  const el=document.getElementById('tokenInput');
  const v=(el&&el.value?el.value:'').trim();
  if(v)return v;
  try{return(localStorage.getItem(TOKEN_STORAGE_KEY)||'').trim();}catch(e){return '';}
}
function onTokenSaved(){
  const t=getToken();
  try{if(t)localStorage.setItem(TOKEN_STORAGE_KEY,t);else localStorage.removeItem(TOKEN_STORAGE_KEY);}catch(e){}
}
function authHeaders(){
  const h={'Accept':'application/json'};
  const t=getToken();
  if(t)h['X-Platform-Token']=t;
  return h;
}
function maskToken(t){
  if(!t)return '(未设置)';
  if(t.length<=12)return t.slice(0,4)+'…';
  return t.slice(0,8)+'…'+t.slice(-4);
}
async function issueToken(){
  const code=(document.getElementById('clientCodeInput').value||'debug').trim();
  showMeta('签发 Token…');
  try{
    const r=await fetch('/api/platform/v1/auth/token/issue',{
      method:'POST',
      headers:{
        'Content-Type':'application/json',
        'Accept':'application/json',
        'X-Platform-Issue-Secret':(document.getElementById('issueSecretInput').value||'').trim()
      },
      body:JSON.stringify({clientCode:code,clientName:'GEO Debug UI'})
    });
    const d=await r.json();
    if(!r.ok||d.code!==0)throw new Error(d.message||('HTTP '+r.status));
    const token=d.data&&d.data.token;
    if(!token)throw new Error('响应无 token');
    document.getElementById('tokenInput').value=token;
    onTokenSaved();
    showMeta('✅ 已签发 '+code+' ('+(d.data.tokenPrefix||'')+')');
    init();
  }catch(e){showMeta('签发失败: '+e.message,true);}
}
async function af(path){
  const lang=getLang();const sep=path.includes('?')?'&':'?';const url=getBase()+path+sep+'lang='+lang;
  const r=await fetch(url,{headers:authHeaders()});
  if(!r.ok){let b='';try{b=await r.text()}catch(e){}throw new Error('HTTP '+r.status+': '+b.slice(0,200));}
  const d=await r.json();
  if(d.code!==undefined&&d.code!==null){if(d.code!==0)throw new Error('业务错误 '+d.code+': '+d.message);return d.data||[];}
  return d;
}
function sh(j){j=j.replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;')
  return j.replace(/"((?:[^"\\]|\\.)*)"\s*:/g,'<span class="json-key">"$1"</span>:').replace(/:\s*"((?:[^"\\]|\\.)*)"/g,':<span class="json-string">"$1"</span>').replace(/\b(-?\d+\.?\d*)\b/g,'<span class="json-number">$1</span>').replace(/\b(true|false)\b/g,'<span class="json-bool">$1</span>').replace(/\bnull\b/g,'<span class="json-null">null</span>');}

let cascadeSelections={};

async function init(){
  buildCascadeHTML();
  try{
    const d=await af('/api/geo/v1/countries');
    countryMeta={};
    const sel=document.getElementById('sel-0');
    sel.innerHTML='<option value="">-- 选择国家 --</option>';
    d.forEach(c=>{
      countryMeta[c.id]={iso2:c.iso2};
      const o=document.createElement('option');o.value=c.id;
      o.textContent=(c.displayName||c.nameCh||c.name||c.nameEn)+' ('+c.iso2+')';sel.appendChild(o);
    });
    sel.disabled=false;
    showJson(d,'GET /api/geo/v1/countries');
    showMeta('GET /api/geo/v1/countries → '+d.length+' 国家');
  }catch(e){showMeta('❌ '+e.message,true);}
}

function buildCascadeHTML(){
  let h=`<div class="reverse-box" style="margin:8px 0 4px">
    <div class="title">经纬度查询</div>
    <div class="row"><label>经度</label><input id="revLon" type="text" placeholder="105.3521674" value="105.3521674"/></div>
    <div class="row"><label>纬度</label><input id="revLat" type="text" placeholder="20.7815783" value="20.7815783"/></div>
    <div class="row"><label>国家</label><input id="revCc" type="text" placeholder="可选 ISO2，如 VN" maxlength="2"/></div>
    <button type="button" onclick="reverseGeocode()">查询 /geocode/reverse</button>
  </div>
  <div class="cascade-select" style="padding-top:4px">`;
  for(let i=0;i<5;i++){
    const ph=i===0?'加载中...':'请先选择上一级';
    h+=`<label style="color:${['#58a6ff','#3fb950','#d29922','#db6d28','#f85149'][i]}">${LEVEL_NAMES[i]||'L'+(i+1)}</label>
        <select id="sel-${i}" onchange="onCascade(${i})" ${i>0?'disabled':''}><option value="">${ph}</option></select>`;
  }
  h+='</div>';
  document.getElementById('cascadeBody').innerHTML=h;
}

async function onCascade(level){
  const sel=document.getElementById('sel-'+level);const val=sel.value;
  for(let i=level+1;i<5;i++){const s=document.getElementById('sel-'+i);s.innerHTML='<option value="">请先选择上一级</option>';s.disabled=true;}
  if(!val){delete cascadeSelections[level];return;}
  cascadeSelections[level]=parseInt(val);
  try{
    const children=await af('/api/geo/v1/regions/children?parentId='+val);
    let pathData=[];try{pathData=await af('/api/geo/v1/regions/'+val+'/path');}catch(e){}
    lastPathData=pathData;
    showJson({selected:{id:parseInt(val),level},children:children.slice(0,100),childrenTotal:children.length,path:pathData},
      'GET /api/geo/v1/regions/children?parentId='+val);
    showMeta('📍 L'+(level+1)+' | 子级:'+children.length+(pathData.length?' path:'+pathData.length+'级':''));
    if(children.length===0)return;
    const ns=document.getElementById('sel-'+(level+1));
    if(!ns)return;
    ns.innerHTML='<option value="">-- 选择下级 --</option>';ns.disabled=false;
    children.forEach(r=>{
      const o=document.createElement('option');o.value=r.id;
      o.textContent=(r.displayName||r.nameCh||r.name||r.nameEn)+' ['+r.regionType+']'+(r.isLeaf?'·末级':'');
      o.dataset.isLeaf=r.isLeaf?'1':'0';ns.appendChild(o);
    });
  }catch(e){showJson({error:e.message},null);}
}

async function onCountryChange(iso2,rootId){
  lastCountryIso=iso2;
  lastTreeRootId=rootId||null;
  const tree=document.getElementById('treeBody');
  tree.innerHTML='<div class="loading">🌳 加载中...</div>';
  const depth=document.getElementById('depthSelect').value;
  let reqTitle='GET /api/geo/v1/regions/tree?countryCode='+encodeURIComponent(iso2)+'&depth='+depth;
  let apiPath='/api/geo/v1/regions/tree?countryCode='+encodeURIComponent(iso2)+'&depth='+depth;
  if(rootId){reqTitle+='&rootId='+rootId;apiPath+='&rootId='+rootId;}
  try{
    const data=await af(apiPath);
    tree.innerHTML='';
    if(data)tree.appendChild(buildNode(data,0));
    showJson(data,reqTitle);
    showMeta('🌳 depth='+depth+' | 已加载');
    switchTab('response');
    filterTree();
  }catch(e){
    tree.innerHTML='<div class="loading" style="color:#f85149">❌ '+e.message+'</div>';
    showJson({error:e.message},reqTitle);
    showMeta('❌ '+e.message,true);
  }
}
function refreshTree(){
  if(!lastCountryIso){showMeta('请先选择国家',true);return;}
  onCountryChange(lastCountryIso,lastTreeRootId);
}

function buildNode(node,level){
  const w=document.createElement('div');w.className='tree-node';w.dataset.id=node.id;w.dataset.level=node.level||level;
  const row=document.createElement('div');row.className='tree-row';row.style.paddingLeft=(level*16)+'px';
  const tg=document.createElement('span');const hasCh=node.children&&node.children.length>0;
  tg.className='toggle'+(hasCh?'':' leaf');tg.textContent='▸';row.appendChild(tg);
  const nm=document.createElement('span');nm.className='node-name';
  nm.textContent=node.displayName||node.nameCh||node.name||node.nameEn||('#'+node.id);row.appendChild(nm);
  const tag=document.createElement('span');tag.className='node-tag';
  const tt=node.regionType||('L'+(node.level||level));const tc=TAG_COLORS[tt]||'#8b949e';
  tag.style.cssText='background:'+tc+'33;color:'+tc;tag.textContent=tt;row.appendChild(tag);
  if(hasCh){const ct=document.createElement('span');ct.className='node-count';ct.textContent=node.children.length+'';row.appendChild(ct);}
  w.appendChild(row);
  if(hasCh){
    const cc=document.createElement('div');cc.className='tree-children collapsed';
    node.children.forEach(c=>cc.appendChild(buildNode(c,level+1)));w.appendChild(cc);
    tg.onclick=function(e){e.stopPropagation();cc.classList.toggle('collapsed');tg.textContent=cc.classList.contains('collapsed')?'▸':'▾';};
  }
  row.onclick=function(e){if(e.target.classList.contains('toggle'))return;treeSelect(node,level,row);};
  return w;
}

async function treeSelect(node,level,rowEl){
  const nm=node.displayName||node.nameCh||node.name||node.nameEn;
  document.querySelectorAll('#treeBody .tree-node.highlight').forEach(el=>el.classList.remove('highlight'));
  if(rowEl)rowEl.closest('.tree-node').classList.add('highlight');
  try{
    const children=await af('/api/geo/v1/regions/children?parentId='+node.id);
    let pathData=[];try{pathData=await af('/api/geo/v1/regions/'+node.id+'/path');}catch(e){}
    lastPathData=pathData;
    showJson({selected:{id:node.id,name:nm,level:node.level},children:children.slice(0,100),childrenTotal:children.length,path:pathData},
      'GET /api/geo/v1/regions/children?parentId='+node.id);
    showMeta('📍 '+nm+' | 子级:'+children.length+(pathData.length?' path:'+pathData.length+'级':''));
    switchTab('response');
  }catch(e){showJson({error:e.message},null);}
}

function showJson(data,title){
  const body=document.getElementById('jsonBody');
  let c=title?'/* '+title+' */\n\n':'';c+=sh(JSON.stringify(data,null,2));
  body.innerHTML=c;body.dataset.rawData=JSON.stringify(data,null,2);body.dataset.requestPath=title||'';
}
function showMeta(t,e){const el=document.getElementById('tabMeta');el.textContent=t;el.style.color=e?'#f85149':'#8b949e';}

function switchTab(tab){
  currentTab=tab;document.querySelectorAll('.json-tabs button').forEach(b=>b.classList.remove('active'));
  const ids={response:'tabResponse',request:'tabRequest',path:'tabPath'};
  const el=document.getElementById(ids[tab]||'tabResponse');if(el)el.classList.add('active');
  const body=document.getElementById('jsonBody');
  if(tab==='response'){
    if(body.dataset.rawData){body.innerHTML=sh(body.dataset.rawData);}
  }else if(tab==='request'){
    body.innerHTML='<span style="color:#8b949e">// 请求信息</span>\n\n<span class="json-key">"method"</span>: <span class="json-string">"GET"</span>\n<span class="json-key">"url"</span>: <span class="json-string">"'+body.dataset.requestPath+'"</span>\n\n<span style="color:#8b949e">// 请求头</span>\n<span class="json-key">"Accept"</span>: <span class="json-string">"application/json"</span>\n<span class="json-key">"X-Platform-Token"</span>: <span class="json-string">"'+maskToken(getToken())+'"</span>';
  }else if(tab==='path'){
    if(lastPathData&&lastPathData.length>0)body.innerHTML=sh(JSON.stringify(lastPathData,null,2));
    else body.innerHTML='<span style="color:#8b949e">// 点击节点查看祖先链</span>';
  }
}

async function cascadeSearch(){
  const inp=document.getElementById('cascadeSearch');const kw=inp.value.trim();if(!kw){showMeta('请输入关键词',true);return;}
  const sel=document.getElementById('sel-0');const countryId=parseInt(sel.value,10);
  const cc=(countryMeta[countryId]&&countryMeta[countryId].iso2)||'';
  if(!cc){showMeta('请先选择国家再搜索',true);return;}
  const rd=document.getElementById('cascadeSearchRes');rd.style.display='block';rd.innerHTML='<div class="sr">搜索中...</div>';
  const reqTitle='GET /api/geo/v1/regions/search?keyword='+encodeURIComponent(kw)+'&countryCode='+cc+'&limit=30';
  try{
    const d=await af('/api/geo/v1/regions/search?keyword='+encodeURIComponent(kw)+'&countryCode='+cc+'&limit=30');
    showJson(d,reqTitle);
    showMeta('🔍 "'+kw+'" → '+d.length+' 条');
    switchTab('response');
    if(!d.length){rd.innerHTML='<div class="sr" style="color:#8b949e">无结果</div>';return;}
    rd.innerHTML='';
    d.slice(0,50).forEach(r=>{
      const div=document.createElement('div');div.className='sr';
      div.innerHTML='<span>'+(r.displayName||r.nameCh||r.name||r.nameEn)+'</span> <span style="color:#8b949e">'+(r.fullPathName||r.regionType||'')+'</span>';
      rd.appendChild(div);
    });
  }catch(e){
    rd.innerHTML='<div class="sr" style="color:#f85149">'+e.message+'</div>';
    showJson({error:e.message},reqTitle);
    showMeta('❌ '+e.message,true);
  }
}

async function reverseGeocode(){
  const lat=(document.getElementById('revLat').value||'').trim();
  const lon=(document.getElementById('revLon').value||'').trim();
  const cc=(document.getElementById('revCc').value||'').trim().toUpperCase();
  if(!lat||!lon){showMeta('请填写经度、纬度',true);return;}
  const q=new URLSearchParams({lat,lon});
  if(cc)q.set('countryCode',cc);
  const lang=getLang();
  if(lang)q.set('lang',lang);
  const reqTitle='GET /api/geo/v1/geocode/reverse?'+q.toString();
  showMeta('反查中…');
  try{
    const r=await fetch(getBase()+'/api/geo/v1/geocode/reverse?'+q.toString(),{headers:authHeaders()});
    const d=await r.json();
    if(!r.ok||(d.code!==undefined&&d.code!==0)){
      throw new Error(d.message||('HTTP '+r.status));
    }
    showJson(d.data,reqTitle);
    showMeta('📍 reverse → '+(d.data&&d.data.display_name?d.data.display_name:(d.data&&d.data.name)||'OK'));
    switchTab('response');
  }catch(e){
    showJson({error:e.message},reqTitle);
    showMeta('❌ '+e.message,true);
    switchTab('response');
  }
}

function filterTree(){
  const kw=document.getElementById('treeFilterInput').value.trim().toLowerCase();
  document.querySelectorAll('#treeBody .tree-node').forEach(el=>{
    const name=(el.querySelector('.node-name')&&el.querySelector('.node-name').textContent||'').toLowerCase();
    el.style.display=!kw||name.includes(kw)?'':'none';
  });
}

function onLangChange(){init();}
(function bootstrapToken(){
  try{
    const saved=localStorage.getItem(TOKEN_STORAGE_KEY);
    if(saved)document.getElementById('tokenInput').value=saved;
  }catch(e){}
})();
init();

const origOnCascade=onCascade;
onCascade=function(level){
  origOnCascade(level);
  if(level===0){
    const sel=document.getElementById('sel-0');const v=sel.value;
    if(v){const m=countryMeta[parseInt(v,10)];if(m)onCountryChange(m.iso2);}
  }
};

// ---------------------------------------------------------------------------
// 内联事件处理器桥接：HTML 中仍有 onclick/onchange/oninput 等内联属性，
// 而 ES module 的顶层函数不会自动成为 window 成员，因此这里显式挂载。
// ---------------------------------------------------------------------------
Object.assign(window, {
  onLangChange,
  onTokenSaved,
  issueToken,
  cascadeSearch,
  refreshTree,
  filterTree,
  switchTab,
  reverseGeocode
});
// 原脚本在末尾用包装函数覆盖了 onCascade（用于联动刷新国家树），这里同步覆盖后的版本。
window.onCascade = onCascade;
