'use strict';

const $ = id => document.getElementById(id);
const batch = 'R6';
const id = 'TB-6C91-R6';
const stages = ['静止', '相机移动', '光源旋转'];
const modes = ['base', 'off', 'on'];
const names = ['原版', '关闭', '开启'];
const relations = ['原版自比', '原版对关闭', '原版对开启'];
const nav = {home:'总览', fps:'帧率分析', visual:'画面对比', review:'异常复核', paths:'渲染路径', method:'数据与方法'};
const many = n => n.toLocaleString('en-US');
const pixels = 960 * 540;
const pct = (n, d = pixels) => (100 * n / d).toFixed(5) + '%';
const sum = (a, j) => a.reduce((n, x) => n + x[j], 0);
const step = f => stages[+f[0]] + ' #' + f.slice(2);
const worst = rows => rows.slice().sort((a,b) => b[2]-a[2] || b[3]-a[3] || b[1]-a[1])[0];
const phaseRows = (rows,p) => rows.filter(q => +q[0][0] === p);
const median = values => values.slice().sort((a,b) => a-b)[Math.floor(values.length/2)];
const active = v => String(Boolean(v));
const colors = i => modes[i];
const links = (href, txt) => `<a href="${href}" target="_blank" rel="noopener">${txt} ↗</a>`;
const file = (name, txt) => links(media + name, txt);
const stamp = t => `${batch} · ${t} · ${t.endsWith('base') ? '10f9dea' : 'dc5b7b0'}`;
const options = (id, label, items, pick, cl='') =>
    `<label class="${cl}">${label}<select id="${id}">${items.map(([v,s]) =>
        `<option value="${v}" ${String(v) === String(pick) ? 'selected' : ''}>${s}</option>`
    ).join('')}</select></label>`;
const buttons = (id, opts, v) =>
    `<div class="segments" id="${id}">${opts.map(([n,l]) =>
        `<button data-set="${id}" data-v="${n}" aria-pressed="${active(String(v)===String(n))}">${l}</button>`
    ).join('')}</div>`;
const table = (id, head, rows, mark=-1) =>
    `<div class="scroll"><table id="${id}"><thead><tr>${head.map(h=>`<th>${h}</th>`).join('')}</tr></thead>
    <tbody>${rows.map((row,i)=>`<tr class="${mark===i?'now':''}">${row.map(v=>`<td>${v}</td>`).join('')}</tr>`).join('')}</tbody></table></div>`;
const action = (k,f,title,view='both') =>
    `<button class="subtle" data-shot="${k}" data-frame="${f}" data-view="${view}" title="${k.replace('_',' → ')} · ${step(f)}">${title}</button>`;

const keys = Object.keys(pairs);
const reverse = k => k.split('_').reverse().join('_');
const canonical = k => Object.hasOwn(pairs,k) ? k : reverse(k);
const relationOf = k => modes.indexOf(k.split('_')[1].slice(2));
const peers = {D:'E', E:'D', F:'D', G:'D', H:'F', L:'K', M:'N'};
let pane = 'visual';
let V = {k:'D3base_D3off', f:'2-8'};
let mode = 'both';
let slide = 50;
let zoom = false;
let samePosition = true;
let peer = 'E';

function pairRows(k) {
    if (Object.hasOwn(pairs,k)) {
        return pairs[k];
    }
    // An absolute difference is symmetric. Side-specific reversals must follow the two original runs.
    return pairs[reverse(k)].map(q => [...q.slice(0,6), q[7], q[6], q[9], q[8]]);
}
function groupLabel(k) {
    const label = {D:'连续主测', E:'连续主测', F:'连续主测', G:'追加复核', H:'同序复核', L:'独立转光', M:'独立移动'};
    return label[k[0]] + '　' + k.replace('_',' → ');
}
function processList(j) {
    const items = keys.filter(k => relationOf(k) === j);
    if (!items.includes(V.k)) {
        items.push(V.k);
    }
    return items.map(k => [k, groupLabel(k)]);
}
function selectFrame(k, frame) {
    const rows = pairRows(k);
    const f = rows.some(q => q[0] === frame) ? frame : worst(rows)[0];
    if (relationOf(k) === 0) {
        peer = k.split('_')[1][0];
    } else if (k[0] !== V.k[0]) {
        peer = peers[k[0]];
    }
    V = {k, f};
}
function changeRelation(j) {
    const left = V.k.split('_')[0];
    const right = j === 0 ? peer+'3base' : left[0]+'3'+modes[j];
    const focus = zoom && samePosition ? V.focus || pairRows(V.k).find(q => q[0] === V.f)[4] : null;
    selectFrame(left+'_'+right, samePosition ? V.f : null);
    V.focus = focus;
}
function changeFrame(f) {
    V.f = f;
    V.focus = null;
}
function imgSrc(k,f) {
    const row = pairs[canonical(k)].find(q => q[0] === f);
    const sources = k.split('_').map(t => t+'_'+f);
    sources.push(row[1] ? canonical(k)+'_'+f : 'zero');
    return sources.map(t => media+'frames/'+t+'.png');
}

function viewer(k,f){
    let [a,c]=k.split('_'),[x,y,z]=imgSrc(k,f);
    const row=pairRows(k).find(x=>x[0]===f);
    const [px,py]=(V.focus||row[4]||'0,0').split(',').map(Number);
    const zoomIn=zoom&&(V.focus||row[1]>0)&&pane==='visual';
    const sx=zoomIn?Math.max(0,Math.min(900,px-30)):0;
    const sy=zoomIn?Math.max(0,Math.min(506.25,py-16.875)):0;
    let label=t=>names[modes.indexOf(t.slice(2))]+' · '+t;
    return `<div class="viewer space ${zoomIn?'zoomed':''}" id="viewer" style="--split:${slide}%;--zx:${-100*sx/60}%;--zy:${-100*sy/33.75}%">
        <img id="before" class="left-img" alt="${stamp(a)}" src="${x}" draggable="false">
        <div class="clip"><img id="after" class="right-img" alt="${stamp(c)}" src="${y}" draggable="false"></div>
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
function visualPage(){
    const {k,f}=V,[a,c]=k.split('_'),j=modes.indexOf(c.slice(2));
    let rows=pairRows(k),pos=rows.findIndex(q=>q[0]===f),q=rows[pos];
    let p=+f[0],n=+f.slice(2),main=rows.length===28;
    const source=(t,m)=>{
        const {warm,start}=runs[t];
        const seq=warm+1+n+(main?p*48:0);
        const kind='方向光阴影';
        return `<div class="panel-tag ${colors(m)}"><b class="key"><i></i>${stamp(t)}</b><div class="caption">${start}　·　${kind}<br>预热 ${many(warm)} 帧　·　更新序号 ${many(seq)}
        ${!media?'':'<br>'+links(media+'../'+t+'/run.args','参数')+'　'+links(media+'../'+t+'/run.log','日志')+'　'+links(media+'../'+t+'/'+f+'.rgba','RGBA')}</div></div>`;
    };
    let max=Math.max(1,...rows.map(q=>q[2]));
    let info=[0,1,2,3].map(h=>{
        const s=rows.filter(x=>h===3||x[0][0]===String(h));
        if(!s.length)return null;
        return [stages[h]||'全程',s.length,many(s.length*518400),many(sum(s,1)),many(sum(s,2)),pct(sum(s,2),s.length*518400),Math.max(...s.map(q=>q[3])),h===0?'—':many(sum(s,8)),h===0?'—':many(sum(s,9))];
    }).filter(Boolean);
    let url=imgSrc(k,f);
    return `<div class="stack"><section class="card">
    <div class="between"><div class="chapter"><h2>JungleFoliage · 同帧对照</h2><span class="tag">仅方向光阴影</span></div><div class="note">${id}　·　${rows.length} 帧　·　960 × 540</div></div>
    <div class="toolbar space">
        ${options('vscene','场景',[[3,'丛林 · JungleFoliage']],3)}
        ${options('vbatch','批次',[[batch,batch]],batch)}
        <div class="relation">
            <label class="position-lock" title="切换对照关系时保持当前阶段和帧号，固定相机和光照方向">
                <input type="checkbox" id="samePosition" ${samePosition?'checked':''}>同一位置
            </label>
            ${options('vtype','对照关系',relations.map((s,i)=>[i,s]),j)}
        </div>
        ${options('vpair','采集进程',processList(j),k,'grow')}
    </div>
    <div class="stage space">
        <div>
            <div class="frameline">
            <button data-step="-1" aria-label="上一采样帧" ${pos===0?'disabled':''}>←</button>
            <select id="vframe" aria-label="显示帧">${rows.map(v=>`<option value="${v[0]}" ${v[0]===f?'selected':''}>${step(v[0])}　·　${many(v[2])} 超差　·　${pct(v[2])}</option>`).join('')}</select>
            <button data-step="1" aria-label="下一采样帧" ${pos===rows.length-1?'disabled':''}>→</button>
            <button data-frame="${worst(rows)[0]}">超差最多</button>
            <button id="zoom" aria-pressed="${active(zoom&&(V.focus||q[1]))}" ${!V.focus&&!q[1]?'disabled':''}>${zoom&&(V.focus||q[1])?'恢复全图':'峰值 ×16'}</button>
            </div>
            ${viewer(k,f)}

            <div class="between space"><b>每帧超差像素</b><span class="caption">柱高按对数显示，点击定位到帧</span></div>
            <div class="trace" id="trace">${rows.map((v,h)=>`<button data-frame="${v[0]}" aria-pressed="${active(h===pos)}" class="${h&&v[0][0]!==rows[h-1][0][0]?'break':''}" title="${step(v[0])} · ${many(v[2])} 个超差"><i style="height:${Math.max(1,Math.log1p(v[2])/Math.log1p(max)*100)}%"></i><span>${v[0].slice(2)}</span></button>`).join('')}</div>
            <div class="caption space">${V.focus?'固定放大位置 ('+V.focus+')。':zoom&&q[1]?'已围绕最大通道差的位置放大 16 倍。':''}${main?'从左至右为静止 2 帧、移动 13 帧、转光 13 帧。':'预热后直接进入'+stages[p]+'，共 13 帧。'}可按键盘左右键逐张比较。</div>
        </div>
        <div class="sidepanel">
            <div>
            <div class="eyeline">FRAME　/　${String(n).padStart(2,'0')}</div>
            <small>${main?stages.slice(0,p).concat(step(f)).join(' → '):'直接进入 '+step(f)} · 超差像素</small>
            <div class="metric" id="frameCount">${many(q[2])} <small>占 ${pct(q[2],518400)}</small></div>
            <p class="note">${p===1?'相机沿轨迹移动':'相机在起点'} · 太阳旋转 ${p===2?n*7.5:0}°</p>
            ${[['非零像素',many(q[1])],['远景带超差',many(regions[canonical(k)][f][1])],['Δ > 8',many(regions[canonical(k)][f][0])],['最大通道差',q[3]+' 级'],['峰值坐标',q[4]||'无'],['超差范围',q[5]||'无']].map(v=>`<div class="between"><span class="note">${v[0]}</span><code>${v[1]}</code></div>`).join('')}
            </div>
            <div class="stack">${source(a,0)}${source(c,j)}</div>
            <div><div class="btns">${url.map((x,m)=>links(x,['左图 PNG','右图 PNG','差值 PNG'][m])).join('')}</div>
            <p class="note space">超差指任一通道绝对差大于 2 级。差值图取最大绝对差，按红 ×32、绿 ×5、蓝 ×1 显示。</p></div>
        </div>
    </div></section>
    <section class="card"><div class="between"><h3>同一组的分段统计</h3><div class="row">${file('frames.csv','逐帧 CSV')}${file('sequences.csv','整段 CSV')}</div></div>
    <p class="note space">${batch} · ${groupLabel(k)} · ${relations[j]}</p>
    <div class="space">${table('phases',['阶段','帧数','像素次','非零','超差','超差占比','最大差','仅右图折返','仅左图折返'],info)}</div>
    <p class="note space">折返统计连续三个采样点中亮度两次变化方向相反且均大于 8 级的位置。运动边缘也会触发，静止两帧不足以判定闪烁。</p>
    <details><summary>每帧坐标、原图与差值</summary><div class="space">${table('individual',['帧','非零','超差','占比','最大差','峰值坐标','超差范围','原图与差值'],rows.map((v,h)=>[
        `<button class="subtle" data-frame="${v[0]}">${step(v[0])}</button>`,many(v[1]),many(v[2]),pct(v[2]),v[3],v[4]||'无',v[5]||'无',imgSrc(k,v[0]).map((s,l)=>links(s,['左','右','差值'][l])).join('　')
    ]),pos)}</div></details>
    </section></div>`;
}

const blocks = [['连续 · 静止','DEFGH',0],['连续 · 相机移动','DEFGH',1],['连续 · 光源旋转','DEFGH',2],['独立 · 相机移动','M',1],['独立 · 光源旋转','L',2]];
const matching = (groups,j) => keys.filter(k=>groups.includes(k[0]) && relationOf(k)===j);
function peakTable() {
    const data = blocks.map(([title,groups,p]) => [title, ...relations.map((_,j) => {
        const candidates = matching(groups,j).map(k=>[k,worst(phaseRows(pairs[k],p))]);
        const [k,q] = candidates.sort((a,b)=>b[1][2]-a[1][2] || b[1][3]-a[1][3])[0];
        return action(k,q[0],`${many(q[2])} · #${q[0].slice(2)}`)+` <small>${pct(q[2])} · ${k.replace('_',' → ')}</small>`;
    })]);
    return table('peaks',['阶段',...relations],data);
}
function homePage() {
    return `<div class="stack">
    <section class="card"><div class="between"><div class="chapter"><h2>JungleFoliage · 单帧最大超差</h2><span class="tag">仅方向光阴影</span></div><span class="note">${id}</span></div>
    <p class="insight space">${conclusions.visual}</p>
    <div class="space">${peakTable()}</div>
    <p class="note space">每格为该阶段超差最多的一帧，点击数量打开同帧对照。任一 RGB 通道之差超过 2 级记为超差，分母为 518,400。连续测含 10 组原版自比，原版对关闭和对开启各 5 组。独立进程每种对照各 1 组。</p></section>
    <section class="card"><div class="between"><h3>离屏帧率 · D/E/F 主测与 G、H 复核</h3>${file('intervals.csv','计时 CSV')}</div>
    <div class="space">${fpsTable()}</div>
    <p class="note space">D/E/F 采用进程中位数，括号为最小值和最大值。G 复核 D，H 复核 F。Vulkan 离屏、TiledDeferredGPU，未测 Windows 呈现。本场景没有局部阴影灯，开启组没有激活图集。</p></section>
    <section class="card"><div class="between"><h3>各组 28 帧或 13 帧累计</h3>${file('sequences.csv','整段统计')}</div>
    <div class="space">${table('totals',['采集进程','对照关系','静止','移动','转光','全程超差','占比','峰值帧','仅左折返','仅右折返'],keys.map(k=>{
        const rows=pairs[k],peak=worst(rows);
        const stats=stages.map((s,p)=>{
            const part=phaseRows(rows,p);
            return part.length?many(sum(part,2)):'—';
        });
        return [groupLabel(k),relations[relationOf(k)],...stats,many(sum(rows,2)),pct(sum(rows,2),rows.length*pixels),
            action(k,peak[0],step(peak[0])+' · '+many(peak[2])),many(sum(rows,9)),many(sum(rows,8))];
    }))}</div>
    <p class="note space">D/E/F/G/H 每对 28 帧，独立转光与移动每对 13 帧。超差占比按每对的总像素次计算。仅左、仅右折返的定义见「异常复核」。</p></section></div>`;
}
function reviewTable(frame) {
    const f='2-'+frame;
    const data = keys.filter(k=>pairs[k].some(q=>q[0]===f)).map(k=>{
        const q=pairs[k].find(v=>v[0]===f);
        const [strong,band]=regions[k][f];
        return [groupLabel(k),relations[relationOf(k)],many(q[1]),action(k,f,many(q[2])),pct(q[2]),many(strong),many(band),q[3],q[4]||'—',action(k,f,'差值','diff')];
    });
    return `<section class="card"><div class="between"><h3>光源旋转 #${frame}　·　${frame*7.5}°</h3>${file('regions.csv','分区 CSV')}</div>
    <div class="space">${table('rotation'+frame,['采集进程','对照关系','非零','超差','占比','Δ > 8','远景带超差','最大差','峰值坐标','查看'],data)}</div>
    <p class="note space">相机固定在起点。连续组更新序号 ${847+frame}，独立组更新序号 ${751+frame}。远景参考带为 y = 260 至 360，全宽 96,960 像素。占比按全图计算。</p></section>`;
}
function reviewPage() {
    return `<div class="stack">
    <section class="card"><h2>JungleFoliage · 转光与亮度变化</h2>
    <p class="insight space">${conclusions.rotate}</p>
    <p class="note space">本轮按相同相机位置、太阳方向和帧号比较。连续组先静止再移动，独立组预热后直接转光。两种采集顺序分别列出，保留所有样本。</p></section>
    ${reviewTable(20)}${reviewTable(24)}${reviewTable(28)}${reviewTable(8)}${reviewTable(12)}
    <section class="card"><h3>折返与闪烁检查</h3>
    <p class="note space">同一阶段连续三个采样点，某像素的亮度先增后减或先减后增，且两次幅度都大于 8 级，记为一次折返。下表为各对照仅右侧出现的折返次数范围，双侧计数见「总览」。</p>
    <div class="space">${table('changes',['采样阶段',...relations],blocks.slice(1).map(([title,groups,p])=>[
        title,...relations.map((s,j)=>{
            const counts=matching(groups,j).map(k=>sum(phaseRows(pairs[k],p),8));
            return counts.length===1?many(counts[0]):many(Math.min(...counts))+'–'+many(Math.max(...counts));
        })
    ]))}</div>
    <p class="note space">${conclusions.temporal}相机移动与转光也可能产生折返。静止仅采首尾，动态按间隔采样，无法排除采样间的短时闪烁。</p></section>
    </div>`;
}

const mainGroups = ['D','E','F'];
const fpsOf = (g,t,p) => runs[g+'3'+t].full[p][0];
const fpsList = (t,p) => mainGroups.map(g => fpsOf(g,t,p));
const formatRange = (values,precision=1) =>
    `<strong>${median(values).toFixed(precision)}</strong> <small>(${Math.min(...values).toFixed(precision)}–${Math.max(...values).toFixed(precision)})</small>`;
const versionColumns = ['原版 10f9dea','关闭 dc5b7b0','开启 dc5b7b0'];
function fpsTable() {
    const cells = stages.map((s,p) => [s+' · D/E/F', ...modes.map(t => formatRange(fpsList(t,p)))]);
    for (const g of ['G','H']) {
        stages.forEach((s,p) => cells.push([s+' · '+g, ...modes.map(t => fpsOf(g,t,p).toFixed(1))]));
    }
    return table('rates',['阶段 · FPS', ...versionColumns],cells);
}
function fpsPage() {
    const profile = [['主视口 CPU','all',0], ['主视口 GPU','all',1], ['阴影 CPU','sh',0], ['阴影 GPU','sh',1]];
    const timePair = x => x.map(v=>v.toFixed(3)).join(' / ');
    const sample = order.filter(k => runs[k].full.length);
    const detail = sample.map(k => {
        const r = runs[k];
        const fps = r.full.map(v => `${v[0].toFixed(1)} <small>(${v[1].toFixed(1)}–${v[2].toFixed(1)})</small>`);
        return [k, k.endsWith('base')?'10f9dea':'dc5b7b0', ...fps, timePair(r.all), timePair(r.sh)];
    });
    return `<div class="stack">
    <section class="card"><div class="between"><h2>JungleFoliage · 离屏帧率</h2>${file('intervals.csv','135 段计时 CSV')}</div>
    <div class="space">${fpsTable()}</div>
    <p class="note space">D、E、F 为三组主测。每个进程先取三轮中位数，再取三个进程的中位数，括号给出三个进程中位数的范围。G 按 D 的顺序重复，H 按 F 的顺序重复。复核值单独列出。</p>
    <p class="insight space">${conclusions.fps}</p>
    <div class="details-list gap">${stages.map((s,p)=>{
        const rates = modes.map(t => median(fpsList(t,p)));
        return `<div><h3>${s} · D/E/F</h3>${rates.map((v,m)=>
            `<div class="scorebar ${modes[m]}"><span>${names[m]}</span><div><i style="width:${v/Math.max(...rates)*100}%"></i></div><b>${v.toFixed(1)}</b></div>`
        ).join('')}</div>`;
    }).join('')}</div></section>
    <section class="card"><div class="between"><h3>静止阶段的主视口与阴影耗时</h3>${file('measurements.txt','性能记录')}</div>
    <div class="space">${table('profile',['D/E/F · 毫秒', ...versionColumns],profile.map(([title,k,i])=>
        [title,...modes.map(t=>formatRange(mainGroups.map(g=>runs[g+'3'+t][k][i]),3))]
    ))}</div>
    <p class="note space">单独采集 180 帧。主视口 CPU 包含记录命令和等待，未单独测队列提交。GPU 为对应范围的执行时间。阴影为主视口的子集，各列不可相加。未测试路线图 P0 的 Windows 呈现基线。</p></section>
    <section class="card"><h3>逐进程结果</h3><div class="space">${table('timings',['进程','实现','静止 FPS','移动 FPS','转光 FPS','主 CPU / GPU ms','阴影 CPU / GPU ms'],detail)}</div>
    <p class="note space">括号给出进程内三次采样的最小值和最大值。逐进程计时在截图之后、性能分析之前独立进行，各阶段每轮保留 150 个完整帧间隔。</p></section></div>`;
}

function pathsPage() {
    const state = order.map(t => [t, names[modes.indexOf(t.slice(2))], runs[t].start, runs[t].warm, runs[t].state]);
    return `<div class="stack"><section class="card">
    <div class="chapter"><h2>JungleFoliage · 渲染路径</h2><span class="tag">仅方向光阴影</span></div>
    <p class="insight space">本轮使用 Vulkan 和 TiledDeferredGPU。场景中有太阳和天光，没有投射阴影的点光或聚光。新版开启组已请求 TileBasedShadows，但预热及结束时图集均未激活。这里能检查该开关对方向光场景的影响，无法衡量局部灯实际使用分块图集的性能。</p>
    <div class="meta-list gap">
    <div><b>原版 · 10f9dea31d54</b><p>ShadowManager、Technique 与 SdfGiLighting 从 tbs-10f9/base 加载。ManagedShadows.glsllib、PBRLighting.j3md 和 SdfGi.glsllib 来自 shared。</p></div>
    <div><b>新版关闭和开启 · dc5b7b0a9941</b><p>ShadowManager 来自 debug。Technique、SdfGiLighting、ManagedShadows.glsllib 和 PBRLighting.j3md 来自 new。SdfGi.glsllib 仍来自 shared。</p></div>
    <div><b>共同依赖</b><p>使用已有 SDK 依赖，配套实现 2719b8e5adc2。VulkanDrv 来自同一份 jme3-vulkan JAR。启动前后核对 173 项文件，每个进程记录实际类、着色器、灯光、GI 和滤镜配置。</p></div>
    <div><b>测试范围</b><p>只覆盖该场景的 Vulkan 离屏路径。未测 Forward、窗口呈现、调试图集或局部灯。RayFlux、TemporalAA、HorizonAO、自动曝光开启，SSGI 关闭。</p></div>
    </div></section>
    <section class="card"><div class="between"><h3>进程顺序与预热状态</h3><div class="row">${file('origins.json','加载记录与校验')}${file('measurements.txt','原始计时与状态')}</div></div>
    <div class="space">${table('state',['进程','开关','启动时间','预热帧数','状态记录'],state)}</div>
    <p class="note space">legacy 为原版路径。off 或 on 之后的 false 表示图集未激活，cross=false 表示未使用跨灯绘制。</p></section></div>`;
}
function methodPage() {
    const files = {
        'frames.csv':'逐帧统计', 'sequences.csv':'分段与全程统计', 'regions.csv':'远景与超差比例', 'rotation20.csv':'转光第 20 帧远景分区',
        'intervals.csv':'完整帧间隔与分位数', 'measurements.txt':'原始间隔与性能记录', 'runs.json':'采集进程',
        'order.txt':'开始与结束时间', 'origins.json':'类与着色器来源', 'continuous.txt':'连续采集程序', 'isolated.txt':'独立采集程序'
    };
    return `<div class="stack">
    <section class="card"><div class="eyeline">TEST LOG　/　${id}</div><h2>JungleFoliage · 采集与测量</h2>
    <p class="note space">R6 是本轮采集编号。所有画面、统计和性能数据均来自本轮独立启动的 23 个进程。524 张 PNG 已逐像素核对原始回读 RGB，638 对画面已复核差值图和统计。没有跨批次配对。</p>
    <div class="meta-list gap">
    <div><b>进程编号</b><p>例如 D3off 表示 D 组、3 号丛林场景、新版关闭。base 是原版，off 和 on 是新版关闭和开启。D 与 G 的顺序均为原版 → 关闭 → 开启。E 为开启 → 原版 → 关闭。F 与 H 为关闭 → 开启 → 原版。每个进程串行启动。</p></div>
    <div><b>三种对照</b><p>五份连续原版两两配成 10 组自比。各组原版分别与本组的新版关闭、开启比较。另有直接转光 L 组与 K 原版、直接移动 M 组与 N 原版。独立进程各有三种对照，共 26 组。交换原版左右图时只统计一次。</p></div>
    <div><b>预热与采样</b><p>模拟步长为 1/160 秒。各预热 750 帧，连续组依次静止、移动、转光，每段 48 帧。静止取第 0、47 帧，另两段取 0、4、…、44、47 帧。独立对照在预热后直接进入相应阶段。更新序号从 1 开始，阶段帧号从 0 开始。</p></div>
    <div><b>相机与光照</b><p>视角 45°，近远裁剪 0.01 和 500。起点 (491.86, 111.83, 393.84)，视向约 (−0.3989, 0.0200, −0.9168)。令 a = 2π × 阶段帧号 / 48，移动偏移为 (1.5 sin a, 0.35 sin 2a, 0.45 (1 − cos a))。转光时相机回起点，太阳方向 (0.82165, −0.42202, 0.38314) 绕 Y 轴旋转 a。</p></div>
    <div><b>画面与差值</b><p>以左上角为原点。每像素取 RGB8 三通道绝对差的最大值 Δ。Δ &gt; 0 为变化，Δ &gt; 2 为超差，另列 Δ &gt; 8。差值图的红、绿、蓝通道依次为 Δ 的 32、5、1 倍，最大值截到 255。统计使用原始 RGB，忽略 Alpha。</p></div>
    <div><b>分母和远景</b><p>一帧 960 × 540 共 518,400 个像素。连续组每对 28 帧共 14,515,200 像素次。独立组每对 13 帧共 6,739,200 像素次。各帧分别计数。远景参考带覆盖全宽的 y = 260 至 360 行，含两端，共 96,960 像素。</p></div>
    <div><b>时间口径</b><p>关闭垂直同步，不设帧率上限。截图后单独计时，静止、移动、转光各 180 帧，重复三轮。每段跳过前 30 帧。FPS 等于 150 除以 150 个相邻 update 入口间隔的总秒数。CSV 的 interval 对应此口径，update 仅含更新函数内部时间。独立对照不测帧率。H 在独立对照结束后按 F 相同顺序和参数追加，独立列出。</p></div>
    <div><b>限制</b><p>计时结束后独立开启 DetailedProfiler 再采 180 帧。主视口 CPU 包含准备、录制及等待，没有隔离队列提交。GPU 单列。未测路线图 P0 的 Windows 窗口呈现、同步与扫描输出。${warnings}</p></div>
    </div></section>
    <section class="card"><h3>原始记录</h3><div class="row gap">${Object.entries(files).map(([n,t])=>file(n,t)).join('')}</div>
    <p class="note space">各帧的 PNG 与差值图可从「画面对比」打开。${media?'本机版另有逐进程的启动参数、日志与 RGBA 原始文件。':'本离线包内含全部 PNG 与测量表，原始 RGBA 和完整日志留在采集机。'}</p></section></div>`;
}

const conclusions = {
    visual: '本轮连续测试的光源旋转 #8 各组为 0–2 个超差像素，#12 均为 0。最大差异在 F 组原版对关闭的转光 #20，4,099 个像素超差，占 0.79070%。按相同顺序复核的 H 组该帧为 0。两组结果均保留。',
    rotate: '连续转光 #20 的 10 对原版自比、5 对原版对开启均为 0 个超差像素。5 对原版对关闭中仅 F 组出现大幅差异。4,099 个超差像素中，4,094 个位于远景带，左、中、右各三分之一分别有 3,531、32、531 个。接下来的 #24、#28、#32、#36 依次降至 307、96、41、14。H 组按相同顺序复核时没有复现。此次数据无法判定触发原因。',
    temporal: 'F 组转光期间仅右侧折返 1,454 次，仅左侧 1,309 次。H 组复核时两侧分别只有 3 次。F 组存在局部时序差异，无法由一次异常认定新版持续闪烁。',
    fps: 'D/E/F 静止中位数为原版 221.0、关闭 220.4、开启 224.2 FPS。移动时开启组的中位数较原版低约 5.2%，转光时高约 7.0%。各组进程范围有重叠，无法单凭帧率判断开关的影响。'
};
const warnings = '各进程均有 ReflectionAllocator 的 Buffer cannot be destroyed 提示。连续测试与直接转光各进程 885 次，直接移动各进程 881 次。没有测定这些提示对时间的影响。';

const pages = {home:homePage, fps:fpsPage, visual:visualPage, review:reviewPage, paths:pathsPage, method:methodPage};
function address() {
    const route = [pane,batch];
    if (pane==='visual') {
        route.push(V.k,V.f,mode,samePosition?'same':'free');
    }
    history.replaceState(null,'','#'+route.join('/'));
}
function render(top=false) {
    $('nav').innerHTML=Object.entries(nav).map(([k,s])=>
        `<button data-go="${k}" ${pane===k?'aria-current="page"':''}>${s}</button>`
    ).join('');
    $('where').textContent='JungleFoliage · '+order.length+' 个进程 · '+many(keys.reduce((n,k)=>n+pairs[k].length,0))+' 对同帧图';
    $('app').innerHTML=pages[pane]();
    attachViewer();
    const tab=document.querySelector('nav [aria-current]');
    if (tab.offsetLeft+tab.offsetWidth>$('nav').scrollLeft+$('nav').clientWidth || tab.offsetLeft<$('nav').scrollLeft) {
        $('nav').scrollLeft=tab.offsetLeft-30;
    }
    if (top) {
        window.scrollTo(0,0);
    }
    address();
}
function loadAddress() {
    const [page,b,k,f,m,position]=location.hash.slice(1).split('/');
    pane=Object.hasOwn(nav,page)?page:'visual';
    if (pane==='visual' && b===batch && k && Object.hasOwn(pairs,canonical(k)) &&
            Object.hasOwn(peers,k[0]) && k.split('_')[0].endsWith('base')) {
        samePosition=position!=='free';
        selectFrame(k,f);
        mode=['left','right','diff'].includes(m)?m:'both';
    }
    render(true);
}
function moveFrame(dx) {
    const rows = pairRows(V.k);
    const q = rows[rows.findIndex(v=>v[0]===V.f)+dx];
    if (q) {
        changeFrame(q[0]);
        render();
    }
}
document.addEventListener('click',e=>{
    const el=e.target.closest('button');
    if (!el) {
        return;
    }
    const d=el.dataset;
    if (el.id==='zoom') {
        zoom=!zoom;
        V.focus=null;
    } else if (d.go) {
        pane=d.go;
        render(true);
        return;
    } else if (d.shot) {
        selectFrame(d.shot,d.frame);
        zoom=false;
        mode=d.view;
        slide=50;
        pane='visual';
        render(true);
        return;
    } else if (d.frame) {
        changeFrame(d.frame);
        render(Boolean(el.closest('details')));
        return;
    } else if (d.step) {
        moveFrame(+d.step);
        return;
    } else if (d.set==='mode') {
        mode=d.v;
        if (mode==='both' && (slide===0||slide===100)) {
            slide=50;
        }
        updateView();
        address();
        return;
    } else {
        return;
    }
    render();
});
document.addEventListener('change',e=>{
    const t=e.target;
    switch(t.id) {
        case 'samePosition':
            samePosition=t.checked;
            address();
            return;
        case 'vtype':
            changeRelation(+t.value);
            break;
        case 'vpair':
            selectFrame(t.value,V.f);
            break;
        case 'vframe':
            changeFrame(t.value);
            break;
        default:
            return;
    }
    render();
    $(t.id).focus({preventScroll:true});
});
document.addEventListener('keydown',e=>{
    if (pane!=='visual'||e.target.matches('input,select')||e.altKey||e.ctrlKey||e.metaKey) {
        return;
    }
    if (e.key==='ArrowLeft'||e.key==='ArrowRight') {
        e.preventDefault();
        moveFrame(e.key==='ArrowLeft'?-1:1);
    }
});
window.addEventListener('hashchange',loadAddress);
loadAddress();
