'use strict';
const el = id => document.getElementById(id);
const phases = ['静止', '相机移动', '光源旋转'];
const statusNames = {base:'原版',off:'关闭',on:'开启'};
const groups = {D:'D · 连续主测',E:'E · 连续主测',F:'F · 连续主测',G:'G · 连续复测',L:'L · 直接转光',M:'M · 直接移动'};
const peers = {D:'E',E:'D',F:'D',G:'D',L:'K',M:'N'};
const options = (node,items,v) => {
    node.replaceChildren(...items.map(([k,l])=>new Option(l,k)));
    node.value = v;
};
const fmt = n => n.toLocaleString('en-US');
const pct = (n,len=1) => (100*n/518400/len).toFixed(5)+'%';
const label = f => phases[f[0]]+' #'+f.slice(2);
const sum = (a,i=2) => a.reduce((n,q)=>n+q[i],0);
const best = rows => rows.slice().sort((a,b)=>b[2]-a[2]||b[3]-a[3]||b[1]-a[1])[0];
const variant = t => t.slice(2);
const addr = (a,b) => a+'_'+b in pairs ? a+'_'+b : b+'_'+a;
const file = s => media+'frames/'+s+'.png';
const sourceLink = (url,title) => `<a target="_blank" rel="noopener" href="${url}">${title} ↗</a>`;
const makeTable = (head,rows) => '<table><thead><tr>'+head.map(d=>'<th>'+d+'</th>').join('')+
    '</tr></thead><tbody>'+rows.map(([id,cells])=>`<tr data-pair="${id}">`+cells.map(d=>'<td>'+d+'</td>').join('')+'</tr>').join('')+'</tbody></table>';
const urls = (a,b,key,row) => [file(a+'_'+row[0]),file(b+'_'+row[0]),file(row[1]?key+'_'+row[0]:'zero')];
const links = u => u.map((s,i)=>sourceLink(s,['左图','右图','差值'][i])).join('');
const available = g => 'DEFG'.includes(g)?Array.from('DEFG').filter(d=>d!==g):[peers[g]];
let group='D', other='E', relation='off', current='2-8', mode='both';
let selected, rows, active, selectedKey, switched='';
function getPair(t) {
    const a=group+'3base', b=t==='base'?other+'3base':group+'3'+t;
    const key=addr(a,b);
    const data=key.startsWith(a+'_')?pairs[key]:pairs[key].map(q=>[...q.slice(0,6),q[7],q[6],q[9],q[8]]);
    return {a,b,key,data};
}
function selectPair(autoPeak=false) {
    ({a:selected,b:active,key:selectedKey,data:rows}=getPair(relation));
    options(el('other'),available(group).map(g=>[g,g+'3base']),other);
    el('other').disabled=available(group).length===1;
    el('group').value=group;
    switched='';
    if (autoPeak) {
        current=best(rows)[0];
    } else if (!rows.some(r=>r[0]===current)) {
        const old=label(current);
        current=rows.find(r=>r[0].slice(2)===current.slice(2))?.[0] || rows[0][0];
        switched=old+' 在本组没有采集，已切至 '+label(current)+'。';
    }
    options(el('frame'),rows.map(q=>[q[0],label(q[0])+'  ·  '+fmt(q[2])+' 超差  ·  '+pct(q[2])]),current);
    const peak=Math.max(1,best(rows)[2]);
    el('strip').innerHTML=rows.map((v,i)=>{
        const title=label(v[0])+'　'+fmt(v[2])+' 超差';
        const h=3+97*Math.log1p(v[2])/Math.log1p(peak);
        return `<button data-frame="${v[0]}" class="${i&&v[0].endsWith('-0')?'start':''}" title="${title}" aria-label="${title}"><i style="height:${h}%"></i></button>`;
    }).join('');
    el('striplab').innerHTML='<span>各帧超差 · 对数刻度</span><span>'+rows.length+' 帧共 '+fmt(sum(rows))+' · '+pct(sum(rows),rows.length)+'</span>';
    el('pairName').textContent=selected+' → '+active+'　'+rows.length+' 帧';
    el('table').innerHTML=makeTable(['阶段与帧','有变化','超差','占比','Δ > 8','最大 Δ','仅左反转','仅右反转','原始数据'],rows.map((r,i)=>{
        const mid=i>0 && i<rows.length-1 && rows[i+1][0][0]===r[0][0] && rows[i-1][0][0]===r[0][0];
        return [r[0],[`<button data-frame="${r[0]}">${label(r[0])}</button>`,fmt(r[1]),fmt(r[2]),pct(r[2]),fmt(regions[selectedKey][r[0]][0]),r[3],mid?fmt(r[9]):'—',mid?fmt(r[8]):'—',links(urls(selected,active,selectedKey,r))]];
    }));
    document.querySelectorAll('#overview tbody tr').forEach(row=>row.classList.toggle('active',row.dataset.pair===selectedKey));
    show();
}
function show() {
    const i=rows.findIndex(q=>q[0]===current);
    const q=rows[i], f=Number(current.slice(2)), phase=Number(current[0]);
    const direct='LM'.includes(group);
    const n=751+f+(direct?0:phase*48);
    const [count8,band,hist]=regions[selectedKey][current];
    el('frame').value=current;
    const pics=urls(selected,active,selectedKey,q);
    ['left','right','diff'].forEach((id,j)=>el(id).src=pics[j]);
    el('sources').innerHTML=links(pics);
    el('where').innerHTML=`<h2>${label(current)}</h2><p>${phase===1?'相机沿轨迹移动':'相机在起点'} · 太阳旋转 ${phase===2?(f*7.5):0}°<br>预热 750 → ${direct?'':phases.slice(0,phase).map(t=>t+' 48 → ').join('')}${phases[phase]}<br>第 ${n} 次更新 · 样本 ${i+1} / ${rows.length}</p>`;
    el('cards').innerHTML=['base','off','on'].map(t=>{
        const p=getPair(t);
        const v=p.data[i][2];
        const text=t==='base'?'原版自比':'原版对'+statusNames[t];
        return `<button data-rel="${t}" aria-pressed="${relation===t}" class="${relation===t?'active':''}"><span><strong class="${t}">${text}</strong><small>${p.a} → ${p.b}</small></span><span><b>${fmt(v)} <small>超差</small></b><em>${pct(v)}</em></span></button>`;
    }).join('');
    const lines=[['变化像素',fmt(q[1])],['Δ > 8',fmt(count8)],['最大 Δ / 坐标',q[1]?q[3]+' / '+q[4]:'0 / —'],['超差范围',q[5]||'—'],['远景带内超差',fmt(band)]];
    if (hist!==null) lines.push(['与 R1 同帧超差重合',fmt(hist)]);
    el('spatial').innerHTML=lines.map(([k,v])=>`<div><span>${k}</span><b>${v}</b></div>`).join('');
    el('status').textContent=switched+' 点击三种对照切换画面。勾选同一位置可锁定阶段和帧号。超差指任一 RGB 通道相差超过 2 级，分母为 518,400 像素。';
    document.querySelectorAll('#strip button').forEach(b=>b.classList.toggle('active',b.dataset.frame===current));
    document.querySelectorAll('#table tbody tr').forEach(b=>b.classList.toggle('active',b.dataset.pair===current));
    display();
    drawCrop();
}
function drawCrop(pos) {
    if(el('crop').hidden)return;
    const r=rows.find(q=>q[0]===current);
    const [x,y]=pos||r[4].split(',').map(Number);
    const rect=el('crop').querySelector('.squares');
    if(!r[1]&&!pos) {
        el('cropLabel').textContent='本帧全部 RGB 像素一致。';
        rect.replaceChildren();
        return;
    }
    el('cropLabel').textContent=(pos?'选中位置':'最大色差位置')+' ('+x+', '+y+') · 原图 32 × 32 像素，白框标出目标像素。双击上方图像可查看其他位置。';
    rect.innerHTML=urls(selected,active,selectedKey,r).map((s,i)=>{
        const d=document.createElement('div');
        d.style.backgroundImage='url("'+s+'")';
        d.style.backgroundSize='3000% 1687.5%';
        d.style.backgroundPosition=(x-16)*100/928+'% '+(y-16)*100/508+'%';
        const tag=document.createElement('span');
        tag.textContent=[selected,active,'差值'][i];
        d.appendChild(tag);
        return d.outerHTML;
    }).join('');
}
function toggleCrop(on){
    el('crop').hidden=!on;
    el('zoom').setAttribute('aria-expanded',String(on));
    el('zoom').textContent=on?'收起细节':'放大峰值';
    drawCrop();
}
el('zoom').onclick=()=>toggleCrop(el('crop').hidden);
el('viewer').ondblclick=e=>{
    const rect=el('viewer').getBoundingClientRect();
    toggleCrop(true);
    drawCrop([Math.min(959,Math.floor((e.clientX-rect.left)*960/rect.width)),Math.min(539,Math.floor((e.clientY-rect.top)*540/rect.height))]);
};
function display() {
    el('viewer').className='viewer '+mode;
    el('lt').textContent=mode==='diff'?'差值图 · 红通道 ×32':'原版 · '+selected;
    el('rt').textContent=mode==='diff'?selected+' → '+active:statusNames[relation]+' · '+active;
    el('lt').hidden=mode==='right';
    el('rt').hidden=mode==='left';
    for(const t of ['left','right','diff']) el(t).hidden=mode!==t && !(mode==='both'&&t!=='diff');
    el('line').hidden=el('split').disabled=mode!=='both';
    document.querySelectorAll('[data-mode]').forEach(b=>b.classList.toggle('active',b.dataset.mode===mode));
    divide();
    history.replaceState(null,'','#'+selected+'_'+active+'/'+current+'/'+mode+'/'+other);
}
function divide() {
    const x=el('split').value+'%';
    el('right').style.clipPath=mode==='both'?'inset(0 0 0 '+x+')':'none';
    el('line').style.left=x;
}
function goFrame(frame,scroll=false) {
    switched='';
    current=frame;
    show();
    if (scroll) el('viewerTop').scrollIntoView();
}
function step(by) {
    const i=rows.findIndex(q=>q[0]===current);
    goFrame(rows[(i+rows.length+by)%rows.length][0]);
}
function changeGroup() {
    group=el('group').value;
    if (!available(group).includes(other)) other=peers[group];
    selectPair(!el('lock').checked);
}
function fromHash() {
    const [key,f,v,peer]=location.hash.slice(1).split('/');
    const [a,b]=key.split('_');
    if(!b||!(a[0] in groups)||!a.endsWith('base')||!pairs[addr(a,b)])return;
    group=a[0];
    relation=variant(b);
    other=relation==='base'?b[0]:available(group).includes(peer)?peer:peers[group];
    if(f && pairs[addr(a,b)].some(r=>r[0]===f))current=f;
    mode=['both','left','right','diff'].includes(v)?v:'both';
    selectPair();
}
function drag(e) {
    const box=el('viewer').getBoundingClientRect();
    el('split').value=100*(e.clientX-box.left)/box.width;
    divide();
}
el('viewer').onpointerdown=e=>{
    if (mode==='both' && e.button===0) {
        el('viewer').setPointerCapture(e.pointerId);
        drag(e);
    }
};
el('viewer').onpointermove=e=>{
    if (el('viewer').hasPointerCapture(e.pointerId)) drag(e);
};
el('split').oninput=divide;
el('group').onchange=changeGroup;
el('other').onchange=()=>{
    other=el('other').value;
    selectPair(!el('lock').checked&&relation==='base');
};
el('frame').onchange=e=>goFrame(e.target.value);
el('back').onclick=()=>step(-1);
el('next').onclick=()=>step(1);
el('peak').onclick=()=>goFrame(best(rows)[0]);
document.addEventListener('keydown',e=>{
    if (e.target.matches('select,input,button,summary')||e.altKey||e.ctrlKey||e.metaKey)return;
    if(e.key==='ArrowLeft'||e.key==='ArrowRight')step(e.key==='ArrowRight'?1:-1);
});
document.addEventListener('click',e=>{
    const btn=e.target.closest('button');
    if(!btn)return;
    const {mode:v,rel,frame,go,peak}=btn.dataset;
    if(v) { mode=v; display(); }
    if(rel) { relation=rel; selectPair(!el('lock').checked); }
    if(frame)goFrame(frame,!!btn.closest('#table'));
    if(go) {
        const [a,b]=go.split('_');
        group=a[0];
        relation=variant(b);
        other=relation==='base'?b[0]:peers[group];
        if(peak)current=peak;
        selectPair();
        el('viewerTop').scrollIntoView();
    }
});
window.addEventListener('hashchange',fromHash);
document.querySelectorAll('[data-file]').forEach(a=>{a.href=media+a.dataset.file;a.target='_blank';});
function overview() {
    const summaryRows=[];
    for(const [type,phase] of [['DEFG',0],['DEFG',1],['DEFG',2],['M',1],['L',2]]) {
        const cells=[(type.length===1?'独立 · ':'连续 · ')+phases[phase]];
        for(const t of ['base','off','on']) {
            const subset=Object.entries(pairs).filter(([key])=>type.includes(key[0])&&key.endsWith(t));
            const peaks=subset.map(([key,data])=>[key,best(data.filter(r=>+r[0][0]===phase))]);
            const [key,q]=peaks.sort((a,b)=>b[1][2]-a[1][2])[0];
            cells.push('<button data-go="'+key+'" data-peak="'+q[0]+'" title="'+key.replace('_',' → ')+'">'+fmt(q[2])+' · #'+q[0].slice(2)+'</button> <small>'+pct(q[2])+'</small>');
        }
        summaryRows.push(['',cells]);
    }
    el('phasePeaks').innerHTML=makeTable(['阶段','原版自比','原版对关闭','原版对开启'],summaryRows);
    const grid=[];
    for(const [k,r] of Object.entries(pairs)) {
        const [a,b]=k.split('_'), t=variant(b);
        const col=[0,1,2].map(i=>r.filter(q=>+q[0][0]===i));
        const peak=best(r);
        const text=t==='base'?'原版自比':'原版对'+statusNames[t];
        grid.push([k,[`<button data-go="${k}">${a} → ${b}</button>`,`<span class="${t}">${text}</span>`,...col.map(x=>x.length?fmt(sum(x)):'—'),fmt(sum(r))+' ('+pct(sum(r),r.length)+')',`<button data-go="${k}" data-peak="${peak[0]}">${label(peak[0])} · ${fmt(peak[2])}</button>`,fmt(sum(r,9))+' / '+fmt(sum(r,8))]]);
    }
    el('overview').innerHTML=makeTable(['左 → 右','对照关系','静止','移动','转光','整段超差与占比','峰值帧','反转仅左 / 仅右'],grid);
    const indexes=[
        ['R1','D3base','D3off','2-8',4089],
        ['R1','D3base','D3off','2-12',647],
        ['R2','D3base','F3base','2-8',4088]
    ];
    el('prior').innerHTML=makeTable(['批次和进程','转光','超差','历史图像'],indexes.map(([batch,a,b,f,n])=>{
        const uri=[a,b,a+'_'+b].map(tag=>media+'previous/'+batch+'_'+tag+'_'+f+'.png');
        return ['', [batch+' · '+a+' → '+b,'#'+f.slice(2),fmt(n),links(uri)]];
    }));
    el('steps').innerHTML=makeTable(['次序','进程','开始时间','预热后状态'],order.map((t,i)=>['',[i+1,t,runs[t].start.slice(-8),t.endsWith('base')?'legacy':'active = false']]));
}
function timing() {
    const modes=['base','off','on'];
    const summary=(col,prec=1)=>{
        const vals=col.slice().sort((a,b)=>a-b).map(v=>v.toFixed(prec));
        return `<strong>${vals[1]}</strong> <small>(${vals[0]}–${vals[2]})</small>`;
    };
    const sample=(t,fn)=>Array.from('DEF',g=>fn(runs[g+'3'+t]));
    const heads=['原版 10f9dea','关闭 dc5b7b0','开启 dc5b7b0'];
    const body=phases.map((p,i)=>['',[p+' · D/E/F',...modes.map(t=>summary(sample(t,r=>r.full[i][0])))]]);
    phases.forEach((p,i)=>body.push(['',[p+' · G',...modes.map(t=>runs['G3'+t].full[i][0].toFixed(1))]]));
    el('timing').innerHTML=makeTable(['阶段 · 离屏 FPS',...heads],body);
    el('prof').innerHTML=makeTable(['D/E/F · 毫秒',...heads],[['主视口 CPU','all',0],['主视口 GPU','all',1],['阴影 CPU','sh',0],['阴影 GPU','sh',1]].map(([title,field,i])=>['',[title,...modes.map(t=>summary(sample(t,r=>r[field][i]),3))]]));
    el('allTime').innerHTML=makeTable(['采集进程','版本','静止 FPS','移动 FPS','转光 FPS','主 CPU / GPU ms','阴影 CPU / GPU ms'],order.filter(t=>runs[t].full.length).map(t=>{
        const r=runs[t];
        const time=v=>v.map(x=>x.toFixed(3)).join(' / ');
        return ['',[t,t.endsWith('base')?'10f9dea':'dc5b7b0',...r.full.map(c=>`${c[0].toFixed(1)} <small>(${c[1].toFixed(1)}–${c[2].toFixed(1)})</small>`),time(r.all),time(r.sh)]];
    }));
}
options(el('group'),Object.entries(groups),group);
overview();
timing();
for (const [key,value] of Object.entries(notes)) el(key).innerHTML=value;
selectInitial();
function selectInitial() {
    if(/^#\w+3base_\w+3(base|off|on)/.test(location.hash))fromHash();
    if(!rows)selectPair();
}
