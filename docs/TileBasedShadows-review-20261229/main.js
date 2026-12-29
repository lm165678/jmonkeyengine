'use strict';
const $ = id => document.getElementById(id);
const stages = ['静止','相机移动','光源旋转'];
const scenes = ['白箱','中庭','飞船','丛林','点光','聚光','混合光'];
const titles = ['TestSDFGI','TestSDFGI2','TestScene5','JungleFoliage','PointLight','SpotLight','Mixed'];
const batches = ['R1','R2','R3'];
const codes = ['9CA6','318B','2329'];
const modes = ['base','off','on'];
const names = ['原版','关闭','开启'];
const pairs = ['原版自比','原版对关闭','原版对开启'];
const nav = {home:'总览',fps:'帧率分析',visual:'画面对比',review:'异常复核',paths:'渲染路径',method:'数据与方法'};
const colors = i => modes[i];
const root = b => '../../build/'+DB[b].folder+'/';
const pic = (b,t) => MEDIA ? 'png/'+MEDIA[b+'/'+t]+'.png' : root(b)+'report/frames/'+t+'.png';
const path = (b,t) => MEDIA ? 'tables/'+b+'/'+t : root(b)+'report/'+t;
const links = (href,txt) => `<a href="${href}" target="_blank" rel="noopener">${txt} ↗</a>`;
const file = (b,t,s) => links(path(b,t),s);
const runlink = (b,t) => MEDIA ? `<code>${b} · ${t}</code>` : links(root(b)+t+'/run.log',t);
const many = n => n.toLocaleString('en-US');
const val = n => many(Math.round(n));
const round = (n,d=2) => n.toFixed(d);
const pct = (n,d) => round(100*n/d,5)+'%';
const ratio = (n,d) => 100*(n/d-1);
const signed = (n,dp=1) => (n>0?'+':'')+round(n,dp)+'%';
const delta = (n,d,dp=1) => `<span class="${Math.abs(ratio(n,d))>5?(n<d?'warn':'good'):'silver'}">${signed(ratio(n,d),dp)}</span>`;
const sum = (a,j) => a.reduce((n,x)=>n+x[j],0);
const median = list => {const q=[...list].sort((a,b)=>a-b);return (q[Math.floor(q.length/2)]+q[Math.floor((q.length-1)/2)])/2};
const span = vs => val(Math.min(...vs))+'–'+val(Math.max(...vs));
const supported = (b,i) => !!DB[b].short[String(i)+'0'];
const available = b => scenes.map((_,i)=>i).filter(i=>supported(b,i));
const list = (b,i,p) => DB[b].short[String(i)+p];
const key = m => `<span class="key ${colors(m)}"><i></i>${names[m]}</span>`;
const stamp = (b,t) => b+' · '+t+' · '+(t.endsWith('base')?'10f9dea':b==='V'?'10F9/new':'dc5b7b0');
const step = f => stages[Number(f[0])]+' #'+f.slice(2);
const active = (v) => v ? 'true':'false';
const options = (id,label,items,pick,cl='') => `<label class="${cl}">${label}<select id="${id}">${items.map(([v,s])=>`<option value="${v}" ${String(v)===String(pick)?'selected':''}>${s}</option>`).join('')}</select></label>`;
const buttons = (id,opts,v) => `<div class="segments" id="${id}">${opts.map(([n,l])=>`<button data-set="${id}" data-v="${n}" aria-pressed="${active(String(v)===String(n))}">${l}</button>`).join('')}</div>`;
const table = (id,head,rows,mark=-1) => `<div class="scroll"><table id="${id}"><thead><tr>${head.map(h=>`<th>${h}</th>`).join('')}</tr></thead><tbody>${rows.map((row,i)=>`<tr class="${mark===i?'now':''}">${row.map(v=>`<td>${v}</td>`).join('')}</tr>`).join('')}</tbody></table></div>`;
const tag = i => `<span class="tag ${i>=4?'live':''}">${i>=4?'开启组激活分块':'仅方向光阴影'}</span>`;
const shotKey = (a,i,m) => a+i+'base_'+a+i+modes[m];
const refs = (i,j) => j===0 ? ['D'+i+'base_E'+i+'base','D'+i+'base_F'+i+'base','E'+i+'base_F'+i+'base'] : [...'DEF'].map(c=>shotKey(c,i,j));
const worst = q => q.reduce((x,y)=>y[2]>x[2]||y[2]===x[2]&&(y[3]>x[3]||y[3]===x[3]&&y[1]>x[1])?y:x);
const primary = (b,i,j,col=2) => refs(i,j).map(k=>({k,y:sum(DB[b].pairs[k],col)})).sort((a,c)=>a.y-c.y)[1];
const action = (b,k,f,title,cl='subtle',diff=false) => `<button class="${cl}" data-shot="${b}:${k}:${f||''}:${diff?'diff':'both'}" title="${b} · ${k.replace('_',' → ')} ${f?step(f):'超差最多的帧'}">${title}</button>`;
const go = (tab,title,cl='subtle')=>`<button data-go="${tab}" class="${cl}">${title}</button>`;
const allScenes = scenes.map((s,i)=>[i,s+' · '+titles[i]]);
const phaseOpts = stages.map((s,i)=>[i,s]);
const prefix = (b,i) => b==='R3' ? (i===0?'XYZ':'STU') : 'S';
const longKey = (c,i,m,p)=>c+i+modes[m]+'_'+p;
const hasLong = (b,i,p) => !!DB[b].long[longKey(prefix(b,i)[0],i,0,p)];
const longData = (b,i,p,m)=>[...prefix(b,i)].map(c=>DB[b].long[longKey(c,i,m,p)]);
const longFPS = (b,i,p)=>modes.map((_,m)=>median(longData(b,i,p,m).map(q=>q.stats[0])));
const allCodes = b=>b==='V'?'TB-10F9 · Forward 补充组':'TB-'+codes[batches.indexOf(b)]+'-'+b;
let pane='home', homeB='R1',homePhase=0,homeCount=2,hero=0;
let slide=50,mode='both', F={b:'R3',i:0,p:1,long:true},V={b:'R2',k:'F3base_F3on',f:'2-8'},review=0;
let current=null,zoom=false;
let samePosition=false;
const highlights=[
 ['R2','F3base_F3on','2-8','丛林远景','4,511 个超差位置中，有 3,961 个也出现在原版自比中。'],
 ['R3','F0base_F0on','2-16','白箱正面','这一帧的 22,740 个超差位置与两次原版的差异完全重合。'],
 ['R1','D2base_D2on','2-47','飞船转光','本帧 274 个像素超差，整轮累计 1,886 个。飞船仅在 R1 测试。'],
 ['R1','D6base_D6on','2-44','混合光边缘','三轮都只有 3 个位置超差，集中在第 44 帧的同一段边缘。']
];
function barRow(v,m,limit,dp=0){
    const amount=dp===0?val(v):round(v,dp);
    return `<div class="scorebar ${colors(m)}"><span>${names[m]}</span><div><i style="width:${v/limit*100}%"></i></div><b>${amount}</b></div>`;
}
function imgSrc(b,k,f){
    let [l,r]=k.split('_'),q=DB[b].pairs[k].find(v=>v[0]===f);
    return [pic(b,l+'_'+f),pic(b,r+'_'+f),pic(b,q[1]?k+'_'+f:'zero')];
}
function viewer(b,k,f){
    current={b,k,f};
    let [a,c]=k.split('_'),[x,y,z]=imgSrc(b,k,f);
    const row=DB[b].pairs[k].find(x=>x[0]===f);
    const [px,py]=(V.focus||row[4]||'0,0').split(',').map(Number);
    const zoomIn=zoom&&(V.focus||row[1]>0)&&pane==='visual';
    const sx=zoomIn?Math.max(0,Math.min(900,px-30)):0;
    const sy=zoomIn?Math.max(0,Math.min(506.25,py-16.875)):0;
    let label=t=>names[modes.indexOf(t.slice(2))]+' · '+t;
    return `<div class="viewer space ${zoomIn?'zoomed':''}" id="viewer" style="--split:${slide}%;--zx:${-100*sx/60}%;--zy:${-100*sy/33.75}%">
        <img id="before" class="left-img" alt="${stamp(b,a)}" src="${x}" draggable="false">
        <div class="clip"><img id="after" class="right-img" alt="${stamp(b,c)}" src="${y}" draggable="false"></div>
        <img id="diffimg" class="diff-img" alt="RGB 最大差值放大图" src="${z}" draggable="false">
        <span class="cut"><b>↔</b></span>
        <span class="side left-tag">${label(a)}</span><span class="side right-tag">${label(c)}</span>
        <span class="amp">差值图　红通道 ×32</span>
        </div>
        <div class="scene-tools">${buttons('mode',[['both','拖动对照'],['left','左图'],['right','右图'],['diff','差值图']],mode)}
        <input type="range" id="slider" aria-label="分界线位置" min="0" max="100" value="${slide}"></div>`;
}
function updateView(){
    const box=$('viewer');
    if(!box)return;
    let k=mode==='left'?100:mode==='right'?0:slide;
    box.style.setProperty('--split',k+'%');
    box.classList.toggle('difference',mode==='diff');
    box.classList.toggle('flat',k===0||k===100);
    box.querySelector('.left-tag').style.visibility=k<21?'hidden':'';
    box.querySelector('.right-tag').style.visibility=k>79?'hidden':'';
    $('slider').value=k;
    $('slider').disabled=mode==='diff';
    $('mode').querySelectorAll('button').forEach(el=>el.setAttribute('aria-pressed',active(el.dataset.v===mode)));
}
function attachViewer(){
    const el=$('viewer');
    if(!el)return;
    updateView();
    const offset=e=>{
        const r=el.getBoundingClientRect();
        slide=Math.max(0,Math.min(100,Math.round(100*(e.clientX-r.left)/r.width)));
        mode='both';
        updateView();
    };
    el.onpointerdown=e=>{
        if(mode==='diff'||e.button!==0)return;
        el.setPointerCapture(e.pointerId);
        offset(e);
    };
    el.onpointerup=()=>address();
    el.onpointermove=e=>{if(el.hasPointerCapture(e.pointerId))offset(e)};
    $('slider').oninput=e=>{mode='both';slide=+e.target.value;updateView()};
}
function homePage(){
    let [b,k,f,h,summary]=highlights[hero],i=Number(k[1]);
    let items=[[0,1],[0,2],[1,0]].map(([i,p])=>{
        let n=longFPS('R3',i,p);
        return `<button class="score-row" data-rate="R3:${i}:${p}:1">
            <div class="between"><strong>${scenes[i]} · ${stages[p]}</strong><span class="pct">${delta(n[2],n[0],2)}</span></div>
            ${n.map((x,m)=>barRow(x,m,Math.max(...n),i?2:0)).join('')}
            </button>`;
    }).join('');
    return `<div class="stack">
    <div class="split">
    <section class="card">
        <div class="between"><div><div class="eyeline">IMAGE CHECK</div><h2>画面一致性</h2></div>${action(b,k,f,'查看这组的全部帧 ↗')}</div>
        <div class="row space">${buttons('hero',highlights.map((a,j)=>[j,a[3]]),hero)}</div>
        ${viewer(b,k,f)}
        <div class="thumb-title"><b>${titles[i]}　·　${step(f)}</b><span class="caption">${b} · 预热 ${many(DB[b].runs[k.split('_')[0]][0])} 帧 · 静止 → 移动 → 转光</span></div>
        <p class="note">${summary}</p>
    </section>
    <section class="card perf-intro">
        <div class="between"><div><div class="eyeline">R3　/　6,000 FRAMES</div><h2>长测帧率 <small>FPS</small></h2></div>${go('fps','查看分段计时 ↗')}</div>
        <div class="score-board">${items}</div>
        <p class="caption">右侧百分比为开启相对原版的变化。各行按自己的最大值缩放。白箱 X、Y、Z，中庭 S、T、U，每种状态取三个进程中位数。</p>
        <div class="insight">三项长测开启后的中位数与原版相差约 1.1% 以内。白箱关闭后三轮均偏低。两场景没有局部投影灯，图集未激活。</div>
    </section></div>
    <section class="card">
        <div class="between"><div><div class="eyeline">SCENE MATRIX</div><h2>场景总表</h2></div>${buttons('homeB',batches.map((x,j)=>[x,['R1 全场','R2 复核','R3 长测批次'][j]]),homeB)}</div>
        <div class="between space"><div class="row"><span class="note">短测 FPS</span>${buttons('homePhase',phaseOpts,homePhase)}</div>
        <div class="row"><span class="note">全程像素次</span>${buttons('homeCount',[[2,'超差 > 2'],[1,'非零 > 0']],homeCount)}</div></div>
        <div class="space">${table('matrix',['场景','原版 FPS','关闭 FPS','开启 FPS','开启变化',...pairs],available(homeB).map(i=>{
            let n=list(homeB,i,homePhase).map(s=>s[0]);
            return [`<button class="subtle" data-rate="${homeB}:${i}:${homePhase}:0">${scenes[i]} · ${titles[i]} ↗</button>`,...n.map(val),delta(n[2],n[0]),...modes.map((_,j)=>{
                let z=primary(homeB,i,j,homeCount);
                return action(homeB,z.k,'',many(z.y),'pillnum'+(z.y>=1000?' heat':''));
            })];
        }))}</div>
        <p class="note space">帧率取所选阶段的 D、E、F 中位数。右三列固定为 28 帧累计像素次的三组中位数，分母为 14,515,200。点击数字可查看对应组的原图和差值。原版自比配对为 D 对 E、D 对 F、E 对 F。</p>
        <p class="note">R1 的点光、聚光和混合光实际使用了分块阴影。白箱、中庭、飞船和丛林沿用方向光阴影。</p>
    </section>
    <div class="story">
        ${[
        ['R1　/　7 个场景','混合光的 167 个像素','关闭后每轮有 167 个像素次变化，最大差为 2 级。开启后三轮各有 3 个超差位置。',3],
        ['R2　/　3 个场景','丛林远处的间歇差异','原版自比也会出现数千个超差位置。第 4 帧与第 8 帧的证据需要分别看。',0],
        ['R3　/　2 个场景','白箱复核与中庭长测','白箱转光第 16 帧的差异在复核时消失。中庭静止长测由单轮扩展到三轮。',2]
        ].map(([r,t,s,i])=>`<button data-review="${i}"><em>${r}</em><b>${t} ↗</b><small>${s}</small></button>`).join('')}
    </div></div>`;
}

function availablePairs(b,i,j){
    return Object.keys(DB[b].pairs).filter(k=>Number(k[1])===i&&k.endsWith(modes[j]));
}
function groupLabel(k){
    let [l,r]=k.split('_');
    let round=l[0]==='V'?'早期 Forward':'LM'.includes(l[0])?(l[0]==='L'?'独立转光':'独立移动'):'ABC'.includes(l[0])?'预检':'GHJ'.includes(r[0])?'追加复核':'连续主测';
    return round+'　'+l+' → '+r;
}
function choosePair(b,i,j){
    const keys=availablePairs(b,i,j);
    const top=keys.slice().sort((x,y)=>sum(DB[b].pairs[y],2)-sum(DB[b].pairs[x],2))[0];
    selectFrame(b,top);
}
function selectFrame(b,k,f){
    let rows=DB[b].pairs[k];
    V={b,k,f:rows.some(q=>q[0]===f)?f:worst(rows)[0]};
}
function changeRelation(j){
    const {b,k,f}=V;
    if(!samePosition){
        choosePair(b,+k[1],j);
        return;
    }
    // The key includes the phase. Moving #8 and rotating #8 are different poses.
    const rows=DB[b].pairs;
    const candidates=availablePairs(b,+k[1],j).filter(id=>rows[id].some(q=>q[0]===f));
    if(!candidates.length){
        return;
    }
    // Prefer the same original process, then a run with the same preceding phases.
    const previous=V.byRelation||{left:k.split('_')[0]};
    previous[modes.findIndex(m=>k.endsWith(m))]=k;
    const next=candidates.find(id=>id===previous[j])
        ||candidates.find(id=>id.startsWith(previous.left+'_'))
        ||candidates.find(id=>rows[id].length===rows[k].length)
        ||candidates[0];
    if(zoom&&!V.focus){
        V.focus=rows[k].find(q=>q[0]===f)[4];
    }
    V.byRelation=previous;
    V.k=next;
}
function changeFrame(f){
    V.f=f;
    V.focus=null;
}
function visualPage(){
    const {b,k,f}=V,i=+k[1],[a,c]=k.split('_'),j=modes.indexOf(c.slice(2));
    let rows=DB[b].pairs[k],pos=rows.findIndex(q=>q[0]===f),q=rows[pos];
    let p=+f[0],n=+f.slice(2),series=DB[b].runs,main=rows.length===28;
    const source=(t,m)=>{
        const [warm,start,,,,,state]=series[t];
        const seq=warm+1+n+(main?p*48:0);
        let kind=state.includes('on true')?(state.includes('cross=true')?'分块 · 跨灯 MDI':'分块 · 分面绘制'):'传统阴影';
        return `<div class="panel-tag ${colors(m)}"><b class="key"><i></i>${stamp(b,t)}</b><div class="caption">${start}　·　${kind}<br>预热 ${many(warm)} 帧　·　更新序号 ${many(seq)}
        ${MEDIA?'':'<br>'+links(root(b)+t+'/run.args','参数')+'　'+links(root(b)+t+'/run.log','日志')+'　'+links(root(b)+t+'/'+f+'.rgba','RGBA')}</div></div>`;
    };
    let max=Math.max(1,...rows.map(q=>q[2]));
    let info=[0,1,2,3].map(h=>{
        const s=rows.filter(x=>h===3||x[0][0]===String(h));
        if(!s.length)return null;
        return [stages[h]||'全程',s.length,many(s.length*518400),many(sum(s,1)),many(sum(s,2)),pct(sum(s,2),s.length*518400),Math.max(...s.map(q=>q[3])),h===0?'—':many(sum(s,8)),h===0?'—':many(sum(s,9))];
    }).filter(Boolean);
    let url=imgSrc(b,k,f);
    return `<div class="stack"><section class="card">
    <div class="between"><div class="chapter"><h2>${titles[i]} · 同帧对照</h2>${tag(i)}</div><div class="note">${allCodes(b)}　·　${rows.length} 帧　·　960 × 540</div></div>
    <div class="toolbar space">
        ${options('vscene','场景',allScenes,i)}
        ${options('vbatch','批次',imageBatches(i).map(x=>[x,x==='V'?'V · Forward':x]),b)}
        <div class="relation">
            <label class="position-lock" title="切换对照关系时保持当前阶段和帧号，固定相机和光照方向">
                <input type="checkbox" id="samePosition" ${samePosition?'checked':''}>同一位置
            </label>
            ${options('vtype','对照关系',pairs.map((s,i)=>[i,s]).filter(([v])=>b!=='V'||v>0),j)}
        </div>
        ${options('vpair','采集进程',availablePairs(b,i,j).map(x=>[x,groupLabel(x)]),k,'grow')}
    </div>
    <div class="stage space">
        <div>
            <div class="frameline">
            <button data-step="-1" aria-label="上一采样帧" ${pos===0?'disabled':''}>←</button>
            <select id="vframe" aria-label="显示帧">${rows.map(v=>`<option value="${v[0]}" ${v[0]===f?'selected':''}>${step(v[0])}　·　${many(v[2])} 超差</option>`).join('')}</select>
            <button data-step="1" aria-label="下一采样帧" ${pos===rows.length-1?'disabled':''}>→</button>
            <button data-frame="${worst(rows)[0]}">超差最多</button>
            <button id="zoom" aria-pressed="${active(zoom&&(V.focus||q[1]))}" ${!V.focus&&!q[1]?'disabled':''}>${zoom&&(V.focus||q[1])?'恢复全图':'峰值 ×16'}</button>
            </div>
            ${viewer(b,k,f)}

            <div class="between space"><b>每帧超差像素</b><span class="caption">柱高按对数显示，点击定位到帧</span></div>
            <div class="trace" id="trace">${rows.map((v,h)=>`<button data-frame="${v[0]}" aria-pressed="${active(h===pos)}" class="${h&&v[0][0]!==rows[h-1][0][0]?'break':''}" title="${step(v[0])} · ${many(v[2])} 个超差"><i style="height:${Math.max(1,Math.log1p(v[2])/Math.log1p(max)*100)}%"></i><span>${v[0].slice(2)}</span></button>`).join('')}</div>
            <div class="caption space">${V.focus?'固定放大位置 ('+V.focus+')。':zoom&&q[1]?'已围绕最大通道差的位置放大 16 倍。':''}${main?'从左至右为静止 2 帧、移动 13 帧、转光 13 帧。':'预热后直接进入'+stages[p]+'，共 13 帧。'}可按键盘左右键逐张比较。</div>
        </div>
        <div class="sidepanel">
            <div>
            <div class="eyeline">FRAME　/　${String(n).padStart(2,'0')}</div>
            <small>${main?stages.slice(0,p).concat(step(f)).join(' → '):'直接进入 '+step(f)} · 超差像素</small>
            <div class="metric">${many(q[2])} <small>占 ${pct(q[2],518400)}</small></div>
            ${[['非零像素',many(q[1])],['最大通道差',q[3]+' 级'],['峰值坐标',q[4]||'无'],['超差范围',q[5]||'无']].map(v=>`<div class="between"><span class="note">${v[0]}</span><code>${v[1]}</code></div>`).join('')}
            </div>
            <div class="stack">${source(a,0)}${source(c,j)}</div>
            <div><div class="btns">${url.map((x,m)=>links(x,['左图 PNG','右图 PNG','差值 PNG'][m])).join('')}</div>
            <p class="note space">超差指任一通道绝对差大于 2 级。差值图取最大绝对差，按红 ×32、绿 ×5、蓝 ×1 显示。</p></div>
        </div>
    </div></section>
    <section class="card"><div class="between"><h3>同一组的分段统计</h3><div class="row">${file(b,'frames.csv','逐帧 CSV')}${file(b,'sequences.csv','整段 CSV')}</div></div>
    <div class="space">${table('phases',['阶段','帧数','像素次','非零','超差','超差占比','最大差','仅右图折返','仅左图折返'],info)}</div>
    <p class="note space">折返统计连续三个采样点中亮度两次变化方向相反且均大于 8 级的位置。运动边缘也会触发，静止两帧不足以判定闪烁。</p>
    <details><summary>每帧坐标、原图与差值</summary><div class="space">${table('individual',['帧','非零','超差','最大差','峰值坐标','超差范围','原图与差值'],rows.map((v,h)=>[
        `<button class="subtle" data-frame="${v[0]}">${step(v[0])}</button>`,many(v[1]),many(v[2]),v[3],v[4]||'无',v[5]||'无',imgSrc(b,k,v[0]).map((s,l)=>links(s,['左','右','差值'][l])).join('　')
    ]),pos)}</div></details>
    </section></div>`;
}
function perfPage(){
    const {i,p}=F;
    const tests=[];
    for(const b of batches.filter(x=>supported(x,i))){
        tests.push({b,long:false,n:list(b,i,p).map(d=>d[0])});
        if(hasLong(b,i,p))tests.push({b,long:true,n:longFPS(b,i,p)});
    }
    const idx=Math.max(0,tests.findIndex(t=>t.b===F.b&&t.long===F.long));
    let {b,long,n}=tests[idx];
    F.b=b;F.long=long;
    const ids=long?prefix(b,i):'DEF';
    const groups=modes.map((v,m)=>[...ids].map(c=>c+i+v));
    const byId=(t)=>long?DB[b].long[t+'_'+p].stats[0]:DB[b].runs[t][2][p][0];
    let showId=ids.split('').map(s=>s+i).join('、');
    const ranges=groups.map(g=>g.map(byId));
    const spots=[...ids].map((c,h)=>{
        let x=ranges.map(g=>g[h]);
        return [b+' · '+c+i,...x.map(z=>round(z)),delta(x[1],x[0]),delta(x[2],x[0])];
    });
    const header=['批次与进程',...modes.map((_,m)=>key(m)+' FPS'),'关闭变化','开启变化'];
    let compare=tests.map((u,h)=>[`<button class="subtle" data-rate="${u.b}:${i}:${p}:${Number(u.long)}">${u.b}　${u.long?'长测':'短测'} · ${u.long?prefix(u.b,i):'DEF'}${i} ↗</button>`,...u.n.map(v=>round(v)),delta(u.n[1],u.n[0]),delta(u.n[2],u.n[0],2)]);
    const hist=long&&p>0;
    const profile=hist?modes.map((_,m)=>[0,1,2,3].map(col=>median(longData(b,i,p,m).map(v=>v.prof[col])))):modes.map((_,m)=>list(b,i,0)[m].slice(3));
    let order=long?(i===0&&p>0?'X 关闭→原版→开启，Y 开启→关闭→原版，Z 原版→开启→关闭。':b==='R2'?(i?'开启→原版→关闭。':'关闭→原版→开启。'):'S 开启→原版→关闭，T 原版→关闭→开启，U 关闭→开启→原版。'):'D 原版→关闭→开启，E 开启→原版→关闭，F 关闭→开启→原版。';
    const note=long?(p===0?'预热 4,000 帧后直接静止，记录 4,001 至 10,000 帧。':'预热 4,000 帧后交替移动、转光 40 轮。每段 180 帧，取第 31 至 180 帧，每阶段 6,000 帧。'):
        `预热 ${many(DB[b].runs['D'+i+'base'][0])} 帧，先采图再计时。静止、移动、转光依次执行三遍，每段 ${i>=4?'420':'180'} 帧，弃前 30 帧。先取进程内中位数，再取三进程中位数。`;
    const detail=groups.flatMap((group,m)=>group.map(t=>{
        if(long){
            const q=DB[b].long[t+'_'+p];
            return [runlink(b,t),key(m),round(q.stats[0]),...q.quarters.map(v=>val(v)),round(q.stats[1],3),round(q.stats[2],3)];
        }
        const r=DB[b].runs[t];
        return [runlink(b,t),key(m),r[1],round(r[2][p][0]),span(r[2][p].slice(1)),round(r[3][p][0])];
    }));
    let longhead=['进程','状态','全段 FPS','1–1,500','1,501–3,000','3,001–4,500','4,501–6,000','P50 ms','P95 ms'];
    const raw=long?(b==='R2'?'steady.csv':'long.csv'):'intervals.csv';
    let extra=Object.keys(DB[b].runs).filter(k=>k[1]===String(i)&&'ABCGHJ'.includes(k[0])).sort((x,y)=>DB[b].runs[x][1].localeCompare(DB[b].runs[y][1]));
    return `<div class="stack"><section class="card">
        <div class="between"><div class="chapter"><h2>帧率分析</h2>${tag(i)}</div><div class="toolbar"><select id="fscene" aria-label="选择性能场景">${allScenes.map(([j,t])=>`<option value="${j}" ${i===j?'selected':''}>${t}</option>`).join('')}</select>${buttons('phase',phaseOpts,p)}</div></div>
        <div class="perfgrid gap"><div>
            <div class="eyeline">${b}　/　${showId}</div>
            <h3>${scenes[i]} · ${stages[p]} · ${long?'长测':'短测'} FPS</h3>
            ${n.map((v,m)=>barRow(v,m,Math.max(...n),2)).join('')}
            <p class="note">相同场景和阶段内以零为起点。下表可以切换批次和计时长度。</p>
        </div><div><div class="eyeline">RUN RANGE</div><h3>${ids.length} 个进程的帧率范围</h3>
            <div class="space">${table('runspan',['状态','最低 FPS','最高 FPS'],ranges.map((q,m)=>[key(m),round(Math.min(...q)),round(Math.max(...q))]))}</div>
        </div></div>
        <div class="space">${table('history',header,compare,idx)}</div>
        <p class="note space">百分比均相对同一行原版，按取整前的数值计算。R2 的 S 组每种状态只测了一次。短测和长测的预热、采图历史与采样长度不同，不合并取平均。</p>
        </section>
        <section class="card"><div class="between"><h3>${b} · ${showId} 逐轮对照</h3>${file(b,raw,'原始计时 CSV')}</div>
        <p class="note space">${note}启动顺序为${order}</p>
        <div class="space">${table('rounds',header,spots)}</div>
        <div class="gap">${table('timing',long?longhead:['进程','状态','启动时间','离屏 FPS','进程内范围','仅 update() FPS'],detail)}</div>
        <p class="note space">${long?'四个分段分别列出连续 1,500 个有效帧的 FPS。P50、P95 为帧间隔的中位数和第 95 百分位，单位为毫秒。':'主表使用相邻更新入口间隔，包含帧尾等待。仅 update() 的旧口径单列。'}</p>
        ${hist?`<div class="insight space">计入每段开始的 30 帧时，每阶段覆盖 7,200 帧。原版、关闭、开启分别为 ${modes.map((v,m)=>val(median(longData(b,i,p,m).map(q=>q.cycle)))).join('、')} FPS。</div>`:''}
        ${extra.length?`<details><summary>同批次预检或追加轮，不计入主测</summary>${table('additional',['运行','计时范围','静止 FPS','移动 FPS','转光 FPS'],extra.map(t=>{
            let r=DB[b].runs[t];return [runlink(b,t),r[2].length?'完整离屏':'仅 update()' ,...(r[2].length?r[2]:r[3]).map(x=>round(x[0]))];
        }))}</details>`:''}</section>
        <section class="card"><div class="between"><h3>${b} · ${hist?showId+' '+stages[p]:'D'+i+'、E'+i+'、F'+i+' 静止'} · 独立分析器耗时</h3>${file(b,hist?'profiles.csv':'summary.csv','分析器数据')}</div>
        <div class="space">${table('prof',['状态','主视口 CPU · ms','主视口 GPU · ms','阴影 CPU · ms','阴影 GPU · ms'],profile.map((q,m)=>[key(m),...q.map(v=>v.toFixed(4))]))}</div>
        <p class="note space">${hist?'动态长测后另测移动、转光各 180 帧。':'静止分析器与计时分开采集。这里使用同批 D、E、F 的静止分析器结果。'}CPU 含准备、录制和等待。阴影属于主视口，不能重复相加。窗口呈现未测。</p>
        </section></div>`;
}


const cases=[
    ['丛林 #8','远处地形的变化也出现在原版自比中','R2 转光第 8 帧，4,511 个超差像素中有 4,508 个落在 y = 260–360。对比同期两次原版，3,961 个位置重合，仍有 550 个位置未重合。同一帧 R1 的两次关闭对照也覆盖了 R2 原版自比全部 4,088 个位置。',
        ['R2 D3base_F3base 2-8','R2 F3base_F3on 2-8','R1 D3base_D3off 2-8','R1 F3base_F3off 2-8']],
    ['丛林 #4 与 #28','同一位置重复出现，复核后也可能消退','第 4 帧的 2,518 个超差位置在 R1 和 R2 完全重合，这一帧 R2 的 D 与 F 原版自比为零。第 28 帧关闭组由 2,477 降到 3。重新启动后直接转光，13 张累计超差依次为原版自比 16、原版对关闭 14、原版对开启 19。连续阶段的差异仍待定位。',
        ['R1 H3base_H3on 2-4','R2 F3base_F3on 2-4','R2 D3base_F3base 2-4','R2 H3base_H3off 2-28','R2 J3base_J3off 2-28','R2 L3base_K3base 2-4','R2 L3base_L3off 2-4','R2 L3base_L3on 2-4']],
    ['白箱 #16','三个对照都包含同一份 F0base','白箱正面在转光第 16 帧出现 22,740 个超差像素。前三组的超差坐标完全相同，其中第一组是两个原版进程。G 组复用 F 组的顺序后，两个跨版本对照在这一帧均为零。保留异常，现有证据无法把它单独归因于开关。',
        ['R3 D0base_F0base 2-16','R3 F0base_F0off 2-16','R3 F0base_F0on 2-16','R3 G0base_G0off 2-16','R3 G0base_G0on 2-16','R3 F0base_G0base 2-16']],
    ['局部光 #44','混合光有三个稳定超差位置','R1 混合光每轮关闭相对原版有 167 个像素次非零，最大差 2 级。开启后每轮 158 个非零，转光第 44 帧在 x = 314–316、y = 293 处超过 2 级，峰值 6 级。点光开启每轮 31 个非零，均在容差内。聚光三轮完全一致。',
        ['R1 D6base_E6base 2-44','R1 D6base_D6off 1-36','R1 D6base_D6on 2-44','R1 E6base_E6on 2-44','R1 F6base_F6on 2-44','R1 D4base_D4on 0-0','R1 D5base_D5on 2-44']],
    ['飞船 #47','飞船只参加了 R1 全场测试','转光阶段的差异也出现在原版自比中。D、E、F 三轮原版对关闭全程超差分别为 990、796、3,246。E 轮最低，F 轮最高，单轮结果无法代表全程稳定性。R2 和 R3 没有重测飞船。',
        ['R1 D2base_E2base 2-47','R1 D2base_F2base 2-47','R1 E2base_F2base 2-47','R1 D2base_D2off 2-47','R1 E2base_E2off 2-47','R1 F2base_F2off 2-47','R1 D2base_D2on 2-47']]
];
function reviewPage(){
    const [label,title,desc,entries]=cases[review];
    const rows=entries.map(s=>{
        const [b,k,f]=s.split(' '),seq=DB[b].pairs[k],q=seq.find(x=>x[0]===f);
        return [b+' · '+k.replace('_',' → '),step(f),many(q[1]),many(q[2]),q[3],seq.length,many(sum(seq,2)),action(b,k,f,'查看差值 ↗','subtle',true)];
    });
    return `<div class="stack"><section class="card"><div class="eyeline">FRAME REVIEW</div>
        <h2>异常帧与复核记录</h2><div class="row space">${buttons('review',cases.map((c,i)=>[i,c[0]]),review)}</div>
        <h3 class="gap">${title}</h3><p class="note space">${desc}</p>
        <div class="space">${table('checks',['批次 · 左图 → 右图','阶段与帧','本帧非零','本帧超差','本帧峰值','总帧数','全程超差','原始证据'],rows)}</div>
        <p class="note space">全程超差按采样帧累计，每帧 518,400 个像素。位置从左上角 (0, 0) 起算。打开差值可切回拖动对照，查看前后采样帧与本轮预热。${review<2?file('R2','locations.csv','丛林坐标交集'):''}</p></section>
        <section class="card"><h3>时间稳定性</h3><p class="note space">R3 白箱转光时，D0base 对 F0base 仅右侧折返 617 次，F0base 对 F0off 为 628 次，对 F0on 为 621 次。这些数字包含正常移动的光影边缘。静止只取两帧，动态约每四帧取一次，无法凭这些数据排除新闪烁。</p>
        <div class="row space">${go('visual','查看逐帧数据 ↗')}${file('R3','sequences.csv','R3 折返统计')}</div></section></div>`;
}
let vphase=0;
function pathPage(){
    const rows=[4,5,6].map(i=>{
        const r=modes.map(m=>DB.V.runs['V'+i+m][3][vphase]);
        const controls=[1,2].map(m=>{
            const k=shotKey('V',i,m),s=DB.V.pairs[k];
            return action('V',k,i===6&&m===2?'2-44':'',many(sum(s,1))+'　/　'+many(sum(s,2))+' ↗');
        });
        return ['V'+i+' · '+scenes[i],...r.map(d=>val(d[0])+' ('+span(d.slice(1))+')'),...controls];
    });
    return `<div class="stack"><section class="card">
    <div class="eyeline">CODE REVIEW　/　10f9dea → dc5b7b0</div><h2>关闭后，哪些逻辑恢复了？</h2>
    <div class="insight space">关闭后按传统方式绘制、绑定及采样阴影。新版仍有开关、材质变体和资源状态判断，运行中关掉还会做一次清理。无法保证 CPU 指令、GPU 二进制、画面及帧率完全相同。</div>
    <div class="meta-list gap">
    <div><b>01　CPU 与 FrameGraph</b><p>ShadowManager 默认关闭。短路条件跳过 planLocalShadows，局部光保留在传统灯光列表。不会添加分块图集、跨灯剔除或分块绘制任务。旧路径原有的 GPU Scene 间接绘制仍可能运行。</p></div>
    <div><b>02　Forward 与 TiledDeferredGPU</b><p>Forward 的 Technique 按当前视口激活状态设置宏。延迟光照由 DeferredResources 选择变体。关闭时均不定义 TILE_BASED_SHADOWS，局部图集采样代码不会编入该变体。旧过滤函数仍用 g_ShadowAtlasSize。</p></div>
    <div><b>03　资源与切换</b><p>关闭时保留传统 ShadowAtlas、ShadowRecords 和可选烘焙图集，不额外绑定分块图集。运行时切回会在下次阴影准备时释放分块资源、恢复传统槽位，并清除体积雾的残留分块参数。</p></div>
    <div><b>04　测试能说明什么</b><p>从新版关闭启动、在新版中先开再关、与旧引擎跨版本比较，回答三个不同问题。混合光的关闭组仍有微小差异。四个大场景没有可投影的局部灯，开关打开时也不会触发分块路径。</p></div></div>
    ${MEDIA?'':`<div class="btns space">${[
        ['java/com/jme3/shadow/ShadowManager.java','阴影调度'],['java/com/jme3/material/Technique.java','前向宏'],['java/com/jme3/renderer/deferred/DeferredResources.java','延迟宏'],['resources/Common/ShaderLib/ManagedShadows.glsllib','采样'],['java/com/jme3/renderer/fog/VolumetricFogRenderer.java','体积雾']
    ].map(([f,l])=>links('../../jme3-core/src/main/'+f,l)).join('')}</div>`}
    </section>
    <section class="card"><div class="eyeline">COVERAGE</div><h2>实际测试范围</h2>
    <div class="space">${table('coverage',['批次与路径','场景','画面','计时'],[
        ['R1 · TiledDeferredGPU','四个原场景及三种局部光','原版自比及开关两组','完整离屏短测'],
        ['R2 · TiledDeferredGPU','白箱、中庭、丛林','连续与独立复核','短测及白箱、中庭单次静止长测'],
        ['R3 · TiledDeferredGPU','白箱、中庭','连续与白箱独立复核','短测及每状态三次长测'],
        ['早期 V · Forward','点光、聚光、混合光','原版对关闭、原版对开启','仅 update()'],
        ['早期示例 · Vulkan 及 OpenGL','四条渲染路径各一例','同一新版先开后关','功能检查']
    ])}</div>
    <p class="note space">R1–R3 的 207 个进程均使用 TiledDeferredGPU。Forward 缺少四个原场景同规格三轮复测、原版自比和完整离屏计时。TiledDeferredGPU 是渲染路径，TileBasedShadows 是单独的局部光阴影开关。</p>
    </section>
    <section class="card"><div class="between"><div><div class="eyeline">附录　/　TB-10F9 · V · Vulkan</div><h2>早期 Forward 对照</h2></div>${buttons('vphase',phaseOpts,vphase)}</div>
    <p class="note space">本组早于 R1，原版为 10f9dea 的 base，关闭及开启使用 tbs-10f9/new 分块构建，未加载后续 debug 增量。各场景按原版、关闭、开启顺序各启动一个进程，预热 480 帧，先按静止、移动、转光采图，再做三轮计时。表中 FPS 为 update() 中位数和范围，部分测试与编译重叠，不宜与主表横向比较。</p>
    <div class="space">${table('forward',['场景','原版 FPS','关闭 FPS','开启 FPS','原版对关闭','原版对开启'],rows)}</div>
    <p class="note space">最后两列为 28 帧累计的非零 / 超差像素次，各自分母为 14,515,200。点击进入同帧对照。三个样例都实际触发分块阴影，混合光还触发跨灯绘制。</p>
    <div class="row space">${file('V','timing.csv','早期计时 CSV')}${file('V','sequences.csv','早期画面 CSV')}${MEDIA?'':file('V','origins.json','早期构建')}</div></section>
    <section class="card"><h3>同一构建先开再关的恢复检查</h3>
    <p class="note space">早期示例在 Vulkan 和 OpenGL 下各测 Forward、Deferred、TiledDeferredCPU、TiledDeferredGPU。800 × 450，取第 1 帧为关闭参考，第 3 帧开启，第 5 帧缩小图块，第 7 帧打开调试图，第 9 帧关闭并恢复，第 11 帧禁用所有阴影。8 组第 9 帧相对各自第 1 帧均为 0 / 360,000 个 RGB 像素变化。该结果只验证示例内的恢复。</p>
    <div class="row space">${['vk','gl'].map(k=>links(MEDIA?'tables/V/demo-'+k+'.txt':root('V')+'demo-'+k+'.log',k==='vk'?'Vulkan 恢复记录':'OpenGL 恢复记录')).join('')}</div></section></div>`;
}

function methodPage(){
    const tableNames={'frames.csv':'逐帧','sequences.csv':'整段','timing.csv':'进程计时','intervals.csv':'完整帧间隔','summary.csv':'短测汇总','profiles.csv':'动态分析器','locations.csv':'坐标交集','long.csv':'长测','steady.csv':'静止长测','ranges.csv':'范围','range-frames.csv':'分帧范围','horizon.csv':'远景区域'};
    return `<div class="stack"><section class="card"><div class="eyeline">TEST LOG　/　2026.12.29</div><h2>从新一轮采集到长测复核</h2>
    <p class="note space">本报告复核已有采集。R1–R3 共 207 个进程，187 组对照，4,696 对同帧图。逐张核对 4,404 张原始 PNG 与帧缓冲 RGB，并重算每对的非零、超差、最大差及差值图。另附早期 Forward 的 9 个进程、6 组对照和 168 对同帧图，均单独计数。</p>
    <div class="space">${table('log',['采集编号','场景范围','进程','对照组','同帧对','复核目的'],[
        ['TB-9CA6-R1','全部 7 个场景',110,107,'2,636','建立原版自比，分开完整帧计时与 update()'],
        ['TB-318B-R2','白箱、中庭、丛林',50,51,'1,338','复核两场景帧率及丛林远景差异'],
        ['TB-2329-R3','白箱、中庭',47,29,722,'将长测扩展到每状态三个进程，复核白箱异常']
    ])}</div>
    <div class="insight space">R2 中庭静止长测，开启比原版低 10.4%。R3 扩大采样后，开启比原版高 0.03%。R3 白箱移动和转光的关闭组则连续三轮偏低，仍需调查。±5% 只作观察线。</div></section>
    <section class="card"><h2>如何读这份报告</h2><div class="meta-list gap">
    <div><b>构建与来源</b><p>原版引擎 10f9dea31d54，新版 dc5b7b0a9941，配套 SDK 2719b8e5adc2。主测原版优先加载 tbs-10f9/base，新版先取 debug 的 ShadowManager 再取 new 类和着色器，后接 shared 与已有 JAR。使用每轮的来源清单确认增量。早期 V 组另列。</p></div>
    <div><b>进程编号</b><p>例如 D0off 为 D 轮、0 号白箱、新版关闭。0–6 依次是白箱、中庭、飞船、丛林、点光、聚光、混合光。base 是原版，off 与 on 为新版。D 轮原版→关闭→开启，E 轮开启→原版→关闭，F 轮关闭→开启→原版。各次串行并重新启动 JVM。</p></div>
    <div><b>采集顺序与历史</b><p>固定模拟步长 1/160 秒，按相同场景的相机路径与灯角采集。七个场景主测预热依次为 1,500、1,500、1,100、750、1,650、1,650、1,650 帧。静止、移动、转光各 48 帧。静止取 0、47，动态取 0、4、…、44、47。图中更新序号从 1 开始，阶段帧从 0 开始。</p></div>
    <div><b>复核与对照</b><p>A、B、C 为预检，G、H、J 为追加轮。L、K 单独转光，M、N 单独移动，预热后直接进入对应阶段。每组 13 帧共 6,739,200 像素次。原版自比只比较不同原版进程，跨版本只比较同轮原版与关闭、原版与开启。</p></div>
    <div><b>画面指标</b><p>按左上角对齐，忽略 Alpha。每像素取 RGB8 三通道绝对差的最大值。大于 0 记非零，大于 2 记超差。整段累计逐帧计数，重复坐标重复计入。差值图把该值分别放大 32、5、1 倍，最高截到 255。统计来自未放大的原图。</p></div>
    <div><b>帧率与 P0 呈现基线</b><p>完整离屏 FPS 为有效帧数除以相邻更新入口间隔总和。采图、计时与分析器分段执行。CPU 记录包含准备、命令录制和等待，GPU 单列。未隔离队列提交，未测路线图 P0 的 Windows 窗口呈现、同步与扫描输出，不能由离屏 FPS 推断实际显示帧率。</p></div>
    </div></section>
    <section class="card"><h2>原始记录</h2><p class="note space">${MEDIA?'离线包内含全部对照 PNG、差值和表格，按内容去重。运行日志、源文件和 RGBA 留在原测试机。':'本机版从各批次的 build 目录读取原图和日志。需要移至另一台电脑时，请完整解压离线包。'}</p>
    <div class="details-list gap">${batches.map(b=>`<div><b>${allCodes(b)}</b><div class="row space">
        ${DB[b].links.map(t=>file(b,t,tableNames[t]||t)).join('')}
        ${file(b,'measurements.md','分批说明')}
        ${MEDIA?'':file(b,'index.html','原报告')+file(b,'origins.json','来源与校验')+(b==='R3'?file(b,'long-origins.json','长测来源'):'')}
    </div></div>`).join('')}</div>
    <div class="row gap">${go('paths','Forward 证据与代码检查 ↗')}${go('review','查看未解决的异常 ↗')}</div>
    </section></div>`;
}
const imageBatches=i=>batches.filter(b=>supported(b,i)).concat(i>=4?['V']:[]);
function gotoPhase(i,p){
    let b=batches.filter(b=>supported(b,i)).at(-1);
    F={b,i,p,long:hasLong(b,i,p)};
}
function render(top=false){
    const isV=pane==='visual'&&V.b==='V';
    current=null;
    $('nav').innerHTML=Object.entries(nav).map(([k,s])=>`<button data-go="${k}" ${pane===k?'aria-current="page"':''}>${s}</button>`).join('');
    $('where').textContent=isV?'早期 V 组 · 9 个进程 · 168 对同帧图':'主测 7 个场景 · 207 个进程 · 4,696 对同帧图';
    document.querySelector('.spec span').textContent=(isV?'Forward':pane==='paths'?'主测 TiledDeferredGPU':'TiledDeferredGPU')+'　 ·　 驱动 621.01';
    document.querySelectorAll('.legend code').forEach((el,i)=>{if(i)el.textContent=isV?'10F9/new':'dc5b7b0'});
    $('app').innerHTML=({home:homePage,fps:perfPage,visual:visualPage,review:reviewPage,paths:pathPage,method:methodPage})[pane]();
    attachViewer();
    const cur=document.querySelector('nav [aria-current]');
    if(cur.offsetLeft+cur.offsetWidth>$('nav').scrollLeft+$('nav').clientWidth||cur.offsetLeft<$('nav').scrollLeft) $('nav').scrollLeft=cur.offsetLeft-30;
    if(top)window.scrollTo(0,0);
    address();
}
function address(){
    const suffix=pane==='visual'?[V.b,V.k,V.f,mode]:pane==='fps'?[F.b,F.i,F.p,+F.long]:pane==='review'?[review]:[];
    if(pane==='visual'&&samePosition){
        suffix.push('same');
    }
    history.replaceState(null,'','#'+[pane,...suffix].join('/'));
}
function loadAddress(){
    let [go,b,k,f,m,position]=location.hash.slice(1).split('/');
    pane=Object.hasOwn(nav,go)?go:'home';
    if(pane==='visual'&&[...batches,'V'].includes(b)&&Object.hasOwn(DB[b].pairs,k)){
        samePosition=position==='same';
        selectFrame(b,k,f);
        mode=['left','right','diff'].includes(m)?m:'both';
    }else if(pane==='fps'&&batches.includes(b)&&supported(b,+k)&&[0,1,2].includes(+f)){
        F={b,i:+k,p:+f,long:m==='1'};
    }else if(pane==='review'&&Number.isInteger(+b)&&cases[+b]){
        review=+b;
    }
    render(true);
}
function moveFrame(dx){
    const seq=DB[V.b].pairs[V.k],pos=seq.findIndex(v=>v[0]===V.f);
    if(seq[pos+dx]){changeFrame(seq[pos+dx][0]);render()}
}
document.addEventListener('click',ev=>{
    const el=ev.target.closest('button');
    if(!el)return;
    const d=el.dataset;
    let top=false;
    if(el.id==='zoom'){
        zoom=!zoom;
        V.focus=null;
    }else if(d.go){
        pane=d.go;top=true;
        if(pane==='home')mode='both';
    }else if(d.rate){
        let [b,i,p,l]=d.rate.split(':');
        top=pane!=='fps';pane='fps';F={b,i:+i,p:+p,long:l==='1'};
    }else if(d.shot){
        let [b,k,f,z]=d.shot.split(':');
        selectFrame(b,k,f);zoom=false;mode=z;slide=50;pane='visual';top=true;
    }else if(d.review!==undefined){
        review=+d.review;pane='review';top=true;
    }else if(d.frame){
        changeFrame(d.frame);top=!!el.closest('details');
    }else if(d.step){
        moveFrame(+d.step);return;
    }else if(d.set){
        switch(d.set){
            case 'hero':hero=+d.v;break;
            case 'homeB':homeB=d.v;break;
            case 'homePhase':homePhase=+d.v;break;
            case 'homeCount':homeCount=+d.v;break;
            case 'review':review=+d.v;break;
            case 'vphase':vphase=+d.v;break;
            case 'phase':F.p=+d.v;F.long=F.long&&hasLong(F.b,F.i,F.p);break;
            case 'mode':
                mode=d.v;
                if(mode==='both'&&(slide===0||slide===100))slide=50;
                updateView();address();return;
        }
    }else return;
    render(top);
});
document.addEventListener('change',ev=>{
    let t=ev.target,s=t.value,i=+V.k[1],j=modes.indexOf(V.k.split('_')[1].slice(2));
    switch(t.id){
        case 'vscene':choosePair(imageBatches(+s).includes(V.b)?V.b:'R1',+s,j);break;
        case 'vbatch':choosePair(s,i,s==='V'&&j===0?1:j);break;
        case 'samePosition':
            samePosition=t.checked;
            V.byRelation=null;
            V.focus=null;
            break;
        case 'vtype':changeRelation(+s);break;
        case 'vpair':selectFrame(V.b,s,V.f);break;
        case 'vframe':changeFrame(s);break;
        case 'fscene':gotoPhase(+s,F.p);break;
        case 'slider':address();return;
        default:return;
    }
    render();
    if(t.id==='samePosition'||t.id==='vtype'){
        $(t.id).focus({preventScroll:true});
    }
});
document.addEventListener('keydown',e=>{
    if(pane!=='visual'||e.target.matches('input,select')||e.altKey||e.ctrlKey||e.metaKey)return;
    if(e.key==='ArrowLeft'||e.key==='ArrowRight'){
        e.preventDefault();moveFrame(e.key==='ArrowLeft'?-1:1);
    }
});
window.addEventListener('hashchange',loadAddress);
loadAddress();
