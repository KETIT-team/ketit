const pptxgen = require('pptxgenjs');
const path = require('path');
const fs = require('fs');
const DIR = __dirname;

const P = v => v / 96;                 // px -> inch
const S = v => v * 0.75;               // px -> pt

const INK='151816', BG='0B0B0B', GREEN='0EA668', DEEP='0B5D3B', MINT='8FE0B0';
const MUTE='646C66', FAINT='9DA39E', LINE='D7DBD9', WARN='B0392F', SOFT='EDF8F2';
const F='Malgun Gothic';

const GIF = process.env.KETIT_GIF === '1';   // 표지를 찢기 GIF로 대체할지
const pres = new pptxgen();
const SLIDES=[];
function newSlide(){
  const s = pres.addSlide();
  s.__n = 0;
  ['addText','addShape','addImage'].forEach(m=>{
    const f = s[m].bind(s);
    s[m] = function(){ s.__n++; return f.apply(null, arguments); };
  });
  SLIDES.push(s);
  return s;
}
// 애니메이션 단계 경계. 이 지점 이후에 추가되는 도형이 다음 웨이브가 된다.
function mark(s,k){ (s.__marks = s.__marks || {})[k] = s.__n; }
pres.defineLayout({ name:'KETIT', width:P(1920), height:P(1080) });
pres.layout = 'KETIT';
pres.author = 'B105'; pres.title = 'KETIT 최종발표';

// ---------- helpers ----------
function T(s, text, o){
  s.addText(text, Object.assign({
    x:P(o.x), y:P(o.y), w:P(o.w), h:P(o.h||60),
    fontFace:F, fontSize:S(o.size||32), bold:o.bold!==false,
    color:o.color||INK, align:o.align||'left', valign:o.valign||'top',
    margin:0, isTextBox:true, lineSpacingMultiple:o.lh||1.2
  }, o.name?{objectName:o.name}:{}, o.extra||{}));
}
function R(s, o){
  const opt = { x:P(o.x), y:P(o.y), w:P(o.w), h:P(o.h),
    fill: o.fill===null ? {type:'none'} : {color:o.fill||'FFFFFF'} };
  if(o.line) opt.line = Object.assign({ color:o.line, width:S(o.lw||5) }, o.dash?{dashType:'dash'}:{});
  const type = o.r ? pres.ShapeType.roundRect : pres.ShapeType.rect;
  if(o.r) opt.rectRadius = P(o.r);
  if(o.name) opt.objectName = o.name;
  s.addShape(type, opt);
}
function BAR(s, o){ // filled rect, no border
  const op = { x:P(o.x), y:P(o.y), w:P(o.w), h:P(o.h), fill:{color:o.c}, line:{color:o.c,width:0.1} };
  if(o.name) op.objectName = o.name;
  s.addShape(pres.ShapeType.rect, op);
}
function LN(s, x1,y1,x2,y2,c,w,dash,name){
  const o = { x:P(Math.min(x1,x2)), y:P(Math.min(y1,y2)), w:P(Math.abs(x2-x1)), h:P(Math.abs(y2-y1)),
    line:{ color:c, width:S(w||4) } };
  if(dash) o.line.dashType='dash';
  o.flipH = (x2<x1); o.flipV = (y2<y1);
  if(name) o.objectName = name;
  s.addShape(pres.ShapeType.line, o);
}
function POLY(s, pts, c, w, name, ln){
  // 상자에 조절점도 넣는다 - 끝점만 보면 한 줄로 누운 곡선은 높이 0이 되어 PowerPoint가 선을 세운다
  const xs=pts.flatMap(q=>q[2]?[q[0],q[2][0],q[2][2]]:[q[0]]), ys=pts.flatMap(q=>q[2]?[q[1],q[2][1],q[2][3]]:[q[1]]);
  const x0=Math.min(...xs), y0=Math.min(...ys);
  const bw=Math.max(...xs)-x0, bh=Math.max(...ys)-y0;
  const pp = pts.map(q=>{
    const o = { x:P(q[0]-x0), y:P(q[1]-y0) };
    if(q[2]) o.curve = { type:'cubic',
      x1:P(q[2][0]-x0), y1:P(q[2][1]-y0), x2:P(q[2][2]-x0), y2:P(q[2][3]-y0) };
    return o;
  });
  const op = { x:P(x0), y:P(y0), w:P(bw), h:P(bh),
    fill:{type:'none'}, line:Object.assign({ color:c, width:S(w) }, ln||{}), points:pp };
  if(name) op.objectName = name;
  s.addShape(pres.ShapeType.custGeom, op);
}
function ICON(s, name, x, y, size, id){ // id가 있으면 objectName - anim.py가 이 이름으로 효과를 붙인다
  s.addImage(Object.assign({ path: path.join(DIR,'icons',name+'.png'), x:P(x), y:P(y), w:P(size), h:P(size) }, id?{objectName:id}:{}));
}
function barcode(s, x, y, w, h, c){
  const widths=[4,8,4,12,4,6,10,4,8,4,12,6,4,10,4,8,12,4,6,4];
  let cx=x; const gap=(w - widths.reduce((a,b)=>a+b,0)) / (widths.length-1);
  widths.forEach(bw=>{ BAR(s,{x:cx,y:y,w:bw,h:h,c:c}); cx+=bw+gap; });
}
// light content slide: ticket header + footer
function page(eyebrow, title, pageNo){
  const s = newSlide();
  s.background = { color:'FFFFFF' };
  R(s,{x:96,y:90,w:1728,h:168,line:INK,lw:5,r:30,fill:'FFFFFF'});
  if(eyebrow) T(s,eyebrow,{x:152,y:126,w:800,h:34,size:24,color:MUTE});
  T(s,title,{x:152,y:158,w:1150,h:76,size:54});
  // 절취선 + 노치
  LN(s,1434,110,1434,238,INK,4,true);
  s.addShape(pres.ShapeType.ellipse,{x:P(1401),y:P(57),w:P(66),h:P(66),fill:{color:'FFFFFF'},line:{color:INK,width:S(5)}});
  BAR(s,{x:1393,y:36,w:82,h:54,c:'FFFFFF'});
  s.addShape(pres.ShapeType.ellipse,{x:P(1401),y:P(225),w:P(66),h:P(66),fill:{color:'FFFFFF'},line:{color:INK,width:S(5)}});
  BAR(s,{x:1393,y:258,w:82,h:54,c:'FFFFFF'});
  // 반권
  s.addText([{text:'KET',options:{color:INK}},{text:'IT',options:{color:GREEN}}],
    {x:P(1472),y:P(112),w:P(300),h:P(40),fontFace:F,fontSize:S(30),bold:true,align:'center',margin:0,isTextBox:true});
  barcode(s,1482,158,260,52,INK);
  T(s,'NO. 20260928-B105',{x:1472,y:218,w:300,h:26,size:16,bold:false,color:FAINT,align:'center'});
  // 푸터
  BAR(s,{x:160,y:980,w:1600,h:2,c:LINE});
  T(s,'KETIT · SSAFY 특화 프로젝트 · B105',{x:160,y:998,w:900,h:28,size:18,bold:false,color:FAINT});
  T(s,String(pageNo),{x:860,y:998,w:900,h:28,size:18,bold:false,color:FAINT,align:'right'});
  s.__chrome = s.__n;
  return s;
}
function kick(s, parts, id){ // parts: [{t,green?}] · id가 있으면 objectName(anim.py용)
  s.addText(parts.map(p=>({text:p.t, options:{color:p.g?DEEP:INK}})),
    Object.assign({x:P(160),y:P(880),w:P(1600),h:P(70),fontFace:F,fontSize:S(44),bold:true,margin:0,isTextBox:true}, id?{objectName:id}:{}));
}
function dark(pageNo){
  const s = newSlide();
  s.background = { color:BG };
  s.addText([{text:'KET',options:{color:'FFFFFF'}},{text:'IT',options:{color:GREEN}}],
    {x:P(1500),y:P(96),w:P(300),h:P(40),fontFace:F,fontSize:S(30),bold:true,align:'right',margin:0,isTextBox:true});
  T(s,'NO. 20260928-B105',{x:1500,y:140,w:300,h:26,size:14,bold:false,color:'4A504B',align:'right'});
  if(pageNo) T(s,String(pageNo),{x:1500,y:1006,w:300,h:26,size:16,bold:false,color:'4A504B',align:'right'});
  s.__chrome = s.__n;
  return s;
}
function pill(s, cx, y, w, label){
  R(s,{x:cx-w/2,y:y,w:w,h:86,r:43,fill:BG,line:MINT,lw:3});
  T(s,label,{x:cx-w/2,y:y+22,w:w,h:44,size:36,color:MINT,align:'center'});
}
function bigNum(s, text, color, sub, pillLabel, pillW){
  if(pillLabel) pill(s,960,273,pillW,pillLabel);
  T(s,text,{x:0,y:pillLabel?400:350,w:1920,h:380,size:pillLabel?300:340,color:color,align:'center',lh:1.0});
  if(sub) T(s,sub,{x:0,y:790,w:1920,h:80,size:60,color:FAINT,align:'center'});
}

// ===================== 01 표지 =====================
{
if (GIF) {
  // 표지가 두 장이다. PowerPoint는 GIF를 장표가 뜨는 순간 자동 재생하므로,
  // "넘겨야 뜯긴다"를 만들려면 앞에 같은 그림의 정지 PNG를 한 장 두는 수밖에 없다.
  // 정지 장표는 GIF의 첫 프레임 그대로라 넘어가는 순간이 보이지 않는다.
  for (const f of ['cover_still.png', process.env.KETIT_GIFFILE || 'cover_b.gif']) {
    const s = pres.addSlide();
    s.background = { color: BG };
    s.addImage({ path: path.join(DIR,'gif',f), x:0, y:0, w:P(1920), h:P(1080) });
  }
} else {
  const s = dark(null);
  const TY=336, BY=745, TEAR=1355, R=22, NR=33;
  const K = R*0.5523, NK = NR*0.5523;
  T(s,'공연 티켓 중고거래',{x:800,y:224,w:1012,h:60,size:38,bold:false,color:'B9BDB2',align:'right'});
  mark(s,'bodyA');
  // 본권 — 절취선 쪽은 테두리가 없다. 노치 4분원 두 개가 그 자리를 맺는다
  POLY(s,[
    [TEAR,TY+NR],
    [TEAR-NR,TY, [TEAR-NK,TY+NR, TEAR-NR,TY+NK]],
    [130,TY],
    [108,TY+R, [130-K,TY, 108,TY+R-K]],
    [108,BY-R],
    [130,BY,   [108,BY-R+K, 130-K,BY]],
    [TEAR-NR,BY],
    [TEAR,BY-NR, [TEAR-NR,BY-NK, TEAR-NK,BY-NR]]
  ],'FFFFFF',5);
  T(s,'SSAFY 특화 프로젝트',{x:168,y:390,w:700,h:36,size:26,color:'FFFFFF'});
  s.addText([{text:'KET',options:{color:'FFFFFF'}},{text:'IT',options:{color:GREEN}}],
    {x:P(164),y:P(430),w:P(860),h:P(170),fontFace:F,fontSize:S(134),bold:true,margin:0,isTextBox:true,lineSpacingMultiple:1.1});
  T(s,'2026.09.28 MON 09:00  ·  삼성화재 유성캠퍼스 105호',{x:168,y:606,w:900,h:44,size:32,bold:false,color:'FFFFFF'});
  T(s,'NO. 20260928-B105',{x:168,y:656,w:600,h:36,size:26,bold:false,color:FAINT});
  barcode(s,1046,594,265,90,'FFFFFF');
  mark(s,'stubA');
  // 반권 — 절취선 점선까지 통째로 떨어져 나간다
  LN(s,TEAR,TY+NR+14,TEAR,BY-NR-14,'FFFFFF',5,true);
  POLY(s,[
    [TEAR,TY+NR],
    [TEAR+NR,TY, [TEAR+NK,TY+NR, TEAR+NR,TY+NK]],
    [1790,TY],
    [1812,TY+R, [1790+K,TY, 1812,TY+R-K]],
    [1812,BY-R],
    [1790,BY,   [1812,BY-R+K, 1790+K,BY]],
    [TEAR+NR,BY],
    [TEAR,BY-NR, [TEAR+NR,BY-NK, TEAR+NK,BY-NR]]
  ],'FFFFFF',5);
  T(s,'ADMIT ONE',{x:1400,y:424,w:375,h:52,size:37,color:'FFFFFF',align:'center'});
  barcode(s,1441,502,291,90,'FFFFFF');
  T(s,'105호',{x:1400,y:612,w:375,h:44,size:32,color:'FFFFFF',align:'center'});
  mark(s,'stubB');
  T(s,'B105 팀',{x:108,y:898,w:400,h:60,size:44,color:'FFFFFF'});
  T(s,'배용호 · 최민서 · 오승주 · 장우창 · 하수연 · 전주현',{x:108,y:960,w:1100,h:44,size:32,bold:false,color:'FFFFFF'});
}
}

// ===================== 02 목차 =====================
{
  const s = dark(2);
  const GOLDLINE='2F3630';
  // 표제 + 위아래 장식선
  function orn(y){
    BAR(s,{x:800,y:y,w:150,h:2,c:GREEN});
    BAR(s,{x:970,y:y,w:150,h:2,c:GREEN});
    s.addShape(pres.ShapeType.diamond,{x:P(950),y:P(y-9),w:P(20),h:P(20),fill:{color:GREEN},line:{color:GREEN,width:0.5}});
  }
  orn(112);
  T(s,'목차',{x:0,y:140,w:1920,h:110,size:84,color:'FFFFFF',align:'center',lh:1.0});
  orn(268);
  // 가운데 세로 축
  BAR(s,{x:959,y:410,w:2,h:200,c:GOLDLINE});
  BAR(s,{x:959,y:672,w:2,h:200,c:GOLDLINE});
  s.addShape(pres.ShapeType.diamond,{x:P(946),y:P(628),w:P(28),h:P(28),fill:{color:GREEN},line:{color:GREEN,width:0.5}});
  const rows=[
    [210, 430,'01','기획 배경','03 – 10'],
    [210, 660,'02','핵심 기능','11 – 14'],
    [1010,430,'03','시연','15'],
    [1010,660,'04','문제 해결','16 – 19']
  ];
  rows.forEach(r=>{
    const [x,y,no,label,range]=r;
    T(s,no,{x:x,y:y,w:210,h:76,size:58,color:GREEN});
    BAR(s,{x:x,y:y+88,w:210,h:2,c:DEEP});
    BAR(s,{x:x+250,y:y-4,w:2,h:98,c:GOLDLINE});
    T(s,label,{x:x+296,y:y+6,w:440,h:62,size:46,color:'FFFFFF'});
    T(s,range,{x:x+296,y:y+74,w:440,h:32,size:24,bold:false,color:'8A918B'});
  });
}

// ===================== 목차 뒤 영상 =====================
// video/intro.mp4 가 있으면 전면에 넣고(클릭 재생), 없으면 자리표시만 둔다.
// 쪽번호를 달지 않는다 - 본문 장 번호와 대본의 「N장」이 그대로다.
// 코덱은 mp4(H.264)여야 Windows·Mac PowerPoint 둘 다 튼다. PDF에는 첫 프레임만 남는다.
{
  const s = dark(0);
  const v = path.join(DIR,'video','intro.mp4');
  // 지금 영상은 세로(1080×1920)다 - 높이를 장에 맞추고 가운데 둔다. 가로 영상으로 바꾸면 VW/VH만 고친다.
  const VW=1080, VH=1920, vh=1080, vw=vh*VW/VH;
  // 표지는 영상 첫 프레임(video/intro-cover.jpg, qlmanage로 뽑음) - 없으면 pptxgenjs 기본 회색 재생 버튼이 뜬다.
  const cv = path.join(DIR,'video','intro-cover.jpg');
  const cover = fs.existsSync(cv) ? 'data:image/jpeg;base64,'+fs.readFileSync(cv).toString('base64') : undefined;
  if(fs.existsSync(v)) s.addMedia({ type:'video', path:v, x:P((1920-vw)/2), y:0, w:P(vw), h:P(vh), cover });
  else T(s,'영상',{x:0,y:480,w:1920,h:120,size:96,color:'4A504B',align:'center'});
}

// ===================== 03~06 검정 숫자 =====================
{ const s=dark(3); bigNum(s,'3','FFFFFF'); }
{ const s=dark(4); bigNum(s,'3분','FFFFFF','만에 전 회차가 매진됐다','못 산 사람',400); }
{ const s=dark(5); bigNum(s,'90','FF8A80'); }
{ const s=dark(6); bigNum(s,'90%','FF8A80','공연 당일에 취소하면 떼는 수수료','못 가게 된 사람',480); }

// ===================== 07 취소표는 잘 나오지 않는다 =====================
{
  const s = page('01 · 기획 배경','취소표는 잘 나오지 않는다',7);
  const base = 740, bw = 240;
  // 높이는 값에서 계산한다 — 손으로 박으면 30%가 90%의 절반처럼 보인다(실측 42.7%).
  // 0%는 막대가 없는 것이 맞다. 축 위에 라벨만 선다.
  const MAXH = 308;
  const cols = [
    {x:200, v:0,  lab:'10일 전까지', c:'C6CBC4', tc:MUTE},
    {x:520, v:10, lab:'9–7일 전',    c:DEEP,     tc:DEEP},
    {x:840, v:20, lab:'6–3일 전',    c:DEEP,     tc:DEEP},
    {x:1160,v:30, lab:'2–1일 전',    c:DEEP,     tc:DEEP},
    {x:1480,v:90, lab:'공연 당일',   c:WARN,     tc:WARN}
  ].map(c=>({...c, h:Math.round(c.v/90*MAXH), pct:c.v+'%'}));
  BAR(s,{x:160,y:base,w:1600,h:4,c:'C6CBC4'});
  cols.forEach(c=>{
    if (c.h > 0) BAR(s,{x:c.x,y:base-c.h,w:bw,h:c.h,c:c.c});
    T(s,c.pct,{x:c.x,y:base-c.h-52,w:bw,h:44,size:c.pct==='90%'?40:34,color:c.tc,align:'center'});
    T(s,c.lab,{x:c.x,y:base+22,w:bw,h:38,size:27,bold:c.pct==='90%',color:c.tc,align:'center'});
  });
  T(s,'공정거래위원회 소비자분쟁해결기준(공연업) · 2024-12-27 개정',{x:160,y:812,w:1600,h:34,size:24,bold:false,color:FAINT,align:'center'});
  kick(s,[{t:'손해라서 '},{t:'취소하지 않는다',g:1}]);
}

// ===================== 08 다루는 건 공연 티켓이다 =====================
{
  // 07의 수수료(공정위 소비자분쟁해결기준 공연업)가 붙는 표가 곧 KETIT의 범위다.
  // 제외 이유는 07과 같은 축이다 - 스포츠는 취소 수수료가 작고, 영화는 당일에도 취소된다. 취소가 손해가 아니면
  // 취소표가 나오니 중고로 살 이유가 약하다(2026-09-27 사용자 판단).
  // 장르는 KOPIS 장르명을 청중 말로 옮겼다(대중음악→콘서트, 서양음악→클래식, 한국음악→국악).
  const s = page('01 · 기획 배경','다루는 건 공연 티켓이다',8);
  // 장표는 티켓 세 장만. 그 밖의 장르와 제외(스포츠 · 영화)는 대본으로 말한다(2026-09-27).
  // 티켓은 헤더와 같은 반권 모양이다 - 테두리 + 절취선 + 위아래 노치.
  ['콘서트','뮤지컬','연극'].forEach((t,i)=>{
    const x=160+i*570, y=470, w=460, h=260, cut=x+w-120;
    R(s,{x:x,y:y,w:w,h:h,r:26,fill:'FFFFFF',line:INK,lw:5});
    LN(s,cut,y+26,cut,y+h-26,INK,4,true);
    s.addShape(pres.ShapeType.ellipse,{x:P(cut-26),y:P(y-26),w:P(52),h:P(52),fill:{color:'FFFFFF'},line:{color:INK,width:S(5)}});
    BAR(s,{x:cut-32,y:y-40,w:64,h:38,c:'FFFFFF'});
    s.addShape(pres.ShapeType.ellipse,{x:P(cut-26),y:P(y+h-26),w:P(52),h:P(52),fill:{color:'FFFFFF'},line:{color:INK,width:S(5)}});
    BAR(s,{x:cut-32,y:y+h+2,w:64,h:38,c:'FFFFFF'});
    T(s,t,{x:x,y:y+h/2-40,w:cut-x,h:80,size:64,align:'center'});
  });
}

// ===================== 09 버리거나, 팔거나 =====================
{
  const s = page('01 · 기획 배경','버리거나, 팔거나',9);
  const base = 780, AX = 330, RX = 1760, DX = 1240;
  BAR(s,{x:AX,y:base,w:RX-AX,h:4,c:'C6CBC4'});
  BAR(s,{x:AX,y:300,w:4,h:base-300,c:'C6CBC4'});
  T(s,'가치',{x:AX+18,y:268,w:200,h:40,size:28,bold:false,color:MUTE,margin:0});
  T(s,'시간',{x:1560,y:800,w:200,h:40,size:28,bold:false,color:MUTE,align:'right',margin:0});

  // 공연일 표시는 주석이다 - 데이터 선보다 뒤에, 점선으로.
  // 기준선을 두지 않는다 - 초록 절벽이 이미 공연일을 표시하고, 기준선은
  // 중고품 곡선을 가로지르며 이 장의 주인공(티켓 모양)에서 눈을 뺏는다.

  // 중고품: 초반에 급하고 뒤로 갈수록 완만하다. 제어점을 직선 위에 얹으면
  // 자로 그은 것처럼 보인다 - 앞쪽 제어점을 아래로 당긴다.
  POLY(s,[[AX,330],[RX,462,[640,416,1180,453]]],'A8B0A8',6);
  ICON(s,'phone',150,306,44);
  T(s,'중고품',{x:204,y:308,w:140,h:44,size:34,color:MUTE,margin:0});

  // 티켓: 한 줄로 이어진다 - 수평 → 절벽 → 0원에서 계속 0. 색을 중간에 바꾸지 않는다.
  // 절벽(공연일 → 0원)은 클릭하면 나타난다(anim.py cl-*) - 말하는 순간에 떨어뜨린다.
  POLY(s,[[AX,530],[DX,530]],DEEP,9);
  POLY(s,[[DX,530],[DX,base],[RX,base]],DEEP,9,'cl-line');
  ICON(s,'ticket2',150,506,46);
  T(s,'티켓',{x:206,y:504,w:140,h:52,size:40,color:DEEP,margin:0});
  s.addShape(pres.ShapeType.ellipse,{x:P(DX-15),y:P(base-15),w:P(30),h:P(30),
    fill:{color:WARN},line:{color:WARN,width:0.5},objectName:'cl-dot'});
  // 「공연일」은 절벽 꼭대기에 얹는다. 옆에 띄워 두면 어디를 가리키는지 안 붙잡힌다.
  R(s,{x:DX-88,y:462,w:176,h:54,r:27,fill:WARN,line:WARN,lw:1,name:'cl-pill'});
  T(s,'공연일',{x:DX-88,y:475,w:176,h:36,size:30,color:'FFFFFF',align:'center',name:'cl-pill-t'});
  T(s,'0원',{x:DX+28,y:base-78,w:340,h:70,size:56,color:WARN,name:'cl-zero'});

  // 구간 - 0원이 된 뒤엔 팔 수조차 없다는 것이 여기서 보인다.

}

// ===================== 10 손을 뗄 수가 없다 =====================
{
  const s = page('01 · 기획 배경','손을 뗄 수가 없다',10);
  // 로고 80 + 간격 20 + 글자 ~310 = 410을 화면 가운데(960)에 둔다. 52/34px은 너무 작았다(2026-09-27).
  s.addImage({ path: path.join(DIR,'ticketbay.png'), x:P(755), y:P(300), w:P(80), h:P(80) });
  T(s,'티켓베이에서',{x:855,y:310,w:420,h:64,size:52,color:INK,margin:0});
  s.addImage({ path: path.join(DIR,'char1.png'), x:P(288), y:P(386), w:P(143), h:P(440) });
  s.addImage({ path: path.join(DIR,'char2.png'), x:P(1490), y:P(386), w:P(139), h:P(440) });
  // 카드 안은 축이 하나여야 한다 - 아이콘·작은 글자·큰 글자를 전부 가운데로.
  R(s,{x:560,y:478,w:420,h:266,r:44,fill:'FFFFFF',line:INK,lw:4});
  ICON(s,'refresh',742,512,56,'tb-refresh');   // anim.py: 한 바퀴씩 끊어서 세 번 - 다시 누르는 동작
  T(s,'하루 종일',{x:560,y:584,w:420,h:40,size:28,bold:false,color:MUTE,align:'center'});
  T(s,'새로고침',{x:560,y:630,w:420,h:80,size:56,align:'center'});
  R(s,{x:990,y:478,w:420,h:266,r:44,fill:'FFFFFF',line:INK,lw:4});
  ICON(s,'arrowdn',1172,512,56,'tb-arrow');    // anim.py: 값이 하나 내려갈 때마다 한 번 툭 내려간다
  // 판매자가 한 번씩 깎는 값 - 새로고침 카드의 「하루 종일」과 같은 자리 · 같은 크기다.
  // 다 뜬 모습이 한 줄이라 PDF로 뽑아도 겹치지 않는다. 마지막 110,000은 15장 계단과 무관한 예시다.
  [['120,000',1002],['115,000',1138],['110,000',1274]].forEach(([t,x],i)=>{
    T(s,t,{x:x,y:584,w:112,h:40,size:28,bold:i===2,color:i===2?INK:MUTE,align:'center',name:'tb-p'+i});
    if(i) T(s,'→',{x:x-24,y:584,w:24,h:40,size:24,bold:false,color:MUTE,align:'center',name:'tb-a'+i});
  });
  T(s,'가격 인하',{x:990,y:630,w:420,h:80,size:56,align:'center'});
  // 라벨은 검정 굵게·크게 — 중간발표 피드백(부록 B)이 그렇게 하라고 했는데 반영이 안 돼 있었다.
  T(s,'구매자',{x:190,y:846,w:350,h:64,size:52,color:INK,align:'center'});
  T(s,'판매자',{x:1386,y:846,w:350,h:64,size:52,color:INK,align:'center'});
}

// ===================== 11 공연 티켓이 알아서 거래된다 =====================
{
  const s = page('02 · 핵심 기능','공연 티켓이 알아서 거래된다',11);
  // 10장과 같은 배치 - 같은 두 사람(같은 그림체의 웃는 전신 · char*_happy.png), 같은 자리의 카드 두 장.
  // 넘기면 표정과 카드 글자만 바뀐다(2026-09-28). 만나는 그림은 15장이 보인다.
  s.addText([{text:'KET',options:{color:INK}},{text:'IT',options:{color:GREEN}},{text:'에서',options:{color:INK}}],
    {x:P(0),y:P(306),w:P(1920),h:P(70),fontFace:F,fontSize:S(56),bold:true,align:'center',margin:0,isTextBox:true});
  s.addImage({ path: path.join(DIR,'char1_happy.png'), x:P(288), y:P(386), w:P(Math.round(440*692/2160)), h:P(440) });
  s.addImage({ path: path.join(DIR,'char2_happy.png'), x:P(1490), y:P(386), w:P(Math.round(440*669/2133)), h:P(440) });
  [[560,'자동구매'],[990,'더치옥션']].forEach(([x,now])=>{
    R(s,{x:x,y:478,w:420,h:266,r:44,fill:'FFFFFF',line:GREEN,lw:6});
    T(s,now,{x:x,y:571,w:420,h:80,size:64,color:DEEP,align:'center'});
  });
  T(s,'구매자',{x:190,y:846,w:350,h:64,size:52,color:INK,align:'center'});
  T(s,'판매자',{x:1386,y:846,w:350,h:64,size:52,color:INK,align:'center'});
}

// ===================== 12 자동구매 파이프라인 =====================
{
  const s = page('02 · 자동구매','조건을 걸어두면 결제까지 끝난다',12);
  R(s,{x:160,y:414,w:1600,h:320,r:22,fill:'FFFFFF',line:DEEP,lw:5});
  const cw = 1600/5;
  // 다섯 칸을 체언으로 끊는다. 「~한다」는 다섯 번 반복되면 읽는 리듬이 죽고,
  // 첫 줄이 수식 / 둘째 줄이 동작인 꼴이 다섯 칸 모두 같아진다.
  // ①은 「카드 · 계좌」가 아니라 「결제 카드」다 - 이 장은 구매자 쪽이고 계좌는 판매자 정산용이다.
  const steps=[['1','결제 카드\n등록',false,'card'],['2','원하는 조건\n설정',false,'sliders'],
               ['3','조건에 맞는\n매물 탐색',true,'target'],['4','조건 일치 시\n자동 결제',true,'zap'],
               ['5','거래 확정 후\n판매자 정산',true,'receipt']];
  steps.forEach((st,i)=>{
    const x = 160 + cw*i;
    if(i>0) BAR(s,{x:x,y:414,w:i===2?5:3,h:320,c:i===2?GREEN:LINE});
    const cx = x + cw/2;
    s.addShape(pres.ShapeType.ellipse,{x:P(cx-22),y:P(442),w:P(44),h:P(44),
      fill:{color: st[2]?GREEN:'E8EAE6'}, line:{color: st[2]?GREEN:'E8EAE6', width:0.5}});
    T(s,st[0],{x:cx-22,y:451,w:44,h:30,size:22,color: st[2]?'FFFFFF':'5D685F',align:'center'});
    ICON(s,st[3],cx-34,506,68);
    T(s,st[1],{x:x+20,y:598,w:cw-40,h:100,size:33,color: st[2]?DEEP:INK,align:'center',lh:1.25});
  });
  // 「여기서부터 자동」 배지는 뺐다 - 아래 사용자 | KETIT 막대가 같은 경계를 누가 하는지까지 보인다(2026-09-28).
  BAR(s,{x:160,y:760,w:640,h:6,c:'C6CBC4'});
  BAR(s,{x:800,y:760,w:960,h:6,c:GREEN});
  T(s,'사용자',{x:160,y:786,w:640,h:46,size:32,color:MUTE,align:'center'});
  T(s,'KETIT',{x:800,y:786,w:960,h:46,size:32,color:DEEP,align:'center'});
}

// ===================== 13 가격은 시간이 내린다 =====================
{
  const s = page('02 · 더치옥션','가격은 시간이 내린다',13);
  // 하락 네 번. 15장 시연과 같은 그림이다 - 176 → 166 → 156 → 146 이고
  // 네 번째는 136이 아니라 최저가 141에서 잘린다(LIST-DUTCH-001). 마지막 단만 낮은 이유다.
  // 주기는 앱 선택지(10분·30분·1시간·3시간·하루) 중 3시간 - 12시간이면 바닥이라 공연 며칠 전에 맞는다.
  // 시연은 1분으로 돌리고 대본에서 그렇게 말한다.
  // 장이 뜨면 계단이 최저가까지 내려오고(auto), 한 번 누르면 구매자 상한(146,000) 점선이 들어와
  // 세 번째 하락에서 자동결제된다(click, ap-*). 팔린 뒤 칸은 흐린 칸을 덮어 흐리게 한다.
  const xs=[160,480,800,1120,1440,1760], ys=[350,430,510,590,630];
  const w=8;
  for(let i=0;i<ys.length;i++){
    // 이름은 anim.py가 쓴다 - 첫 가로 칸만 처음부터 있고, 나머지는 세로(dz-d) → 가로(dz-r) 순으로 내려온다.
    BAR(s,{x:xs[i],y:ys[i],w:xs[i+1]-xs[i],h:w,c:DEEP,name: i?'dz-r'+(i-1):undefined});
    if(i<ys.length-1){
      BAR(s,{x:xs[i+1]-w,y:ys[i],w:w,h:ys[i+1]-ys[i]+w,c:DEEP,name:'dz-d'+i});
      if(i < ys.length-2){
        ICON(s,'clock',xs[i+1]+14,ys[i]+14,44,'dz-c'+i);
        T(s,'−10,000원',{x:xs[i+1]+70,y:ys[i]+20,w:220,h:36,size:26,color:MUTE,name:'dz-l'+i});
      }
    }
  }
  s.addShape(pres.ShapeType.ellipse,{x:P(148),y:P(ys[0]-12),w:P(30),h:P(30),fill:{color:DEEP},line:{color:DEEP,width:0.5}});
  s.addShape(pres.ShapeType.ellipse,{x:P(1746),y:P(ys[4]-12),w:P(30),h:P(30),fill:{color:GREEN},line:{color:GREEN,width:0.5},objectName:'dz-dot'});
  T(s,'시작가 176,000원',{x:180,y:ys[0]-68,w:500,h:50,size:36});
  // 최저가는 회색 - 클릭 뒤 흐려지는 구간 위에서 초록 굵은 글자가 가장 세 보였다. 주인공은 계단과 자동결제다.
  T(s,'최저가 141,000원',{x:1260,y:ys[4]+32,w:500,h:50,size:32,color:MUTE,align:'right',name:'dz-floor'});
  // 시간축 - 눈금은 하락 시점(xs[1..4])에 맞춘다
  BAR(s,{x:160,y:760,w:1600,h:3,c:LINE});
  ['판매 시작','3시간','6시간','9시간','12시간'].forEach((t,i)=>{
    BAR(s,{x:xs[i]-1,y:752,w:3,h:19,c:FAINT});
    T(s,t,{x:i?xs[i]-150:xs[i],y:782,w:300,h:36,size:24,color:MUTE,align:i?'center':'left'});
  });
  // ---- 클릭: 자동구매가 만난다
  BAR(s,{x:xs[3],y:ys[3],w:xs[4]-xs[3],h:w,c:LINE,name:'ap-f0'});
  BAR(s,{x:xs[4]-w,y:ys[3],w:w,h:ys[4]-ys[3]+w,c:LINE,name:'ap-f1'});
  BAR(s,{x:xs[4],y:ys[4],w:xs[5]-xs[4],h:w,c:LINE,name:'ap-f2'});
  s.addShape(pres.ShapeType.ellipse,{x:P(1746),y:P(ys[4]-12),w:P(30),h:P(30),fill:{color:LINE},line:{color:LINE,width:0.5},objectName:'ap-f3'});
  LN(s,160,ys[3]+w/2,1760,ys[3]+w/2,GREEN,4,true,'ap-line');
  T(s,'구매자 상한 146,000원',{x:160,y:ys[3]-46,w:600,h:40,size:28,color:GREEN,name:'ap-label'});
  s.addShape(pres.ShapeType.ellipse,{x:P(xs[3]-30),y:P(ys[3]+w/2-26),w:P(52),h:P(52),fill:{color:GREEN},line:{color:GREEN,width:0.5},objectName:'ap-meet'});
  T(s,'자동결제',{x:xs[3]-60,y:ys[3]+40,w:260,h:52,size:40,color:DEEP,name:'ap-meet-t'});
  kick(s,[{t:'둘 다 안 보고 있어도, '},{t:'만나면 팔린다',g:1}],'ap-kick');
}

// ===================== 14 챗봇 =====================
{
  const s = page('02 · 검색 챗봇','말로 찾는다',14);
  R(s,{x:160,y:420,w:1600,h:130,r:22,fill:'FFFFFF',line:DEEP,lw:5});
  T(s,'“처절하면서 슬픈 뮤지컬, 10만 원 이하로”',{x:200,y:452,w:1520,h:70,size:44});
  T(s,'↓',{x:160,y:580,w:1600,h:80,size:56,color:GREEN,align:'center',name:'ch-arrow'});   // 칩과 함께 뜬다
  // 칩은 예문과 하나씩 대응하고, 글자는 앱 칩 표기 그대로다(features/search/chat.ts chipsOf).
  // 분위기·줄거리는 주제 칩으로 받는다(SRCH-BOT-022·023). 어떻게 찾는지는 18장이 말한다.
  // 칩 이름(ch-i-*)은 anim.py가 쓴다 - 하나씩 뜬다.
  const chips=[['장르 뮤지컬','ticket'],['장당 100,000원 이하','won'],['주제 · 처절하면서 슬픈','drama']];
  const CH=76, cw=c=>130 + c.replace(/[ ,·]/g,'').length*28 + (c.match(/[ ,·]/g)||[]).length*10;
  let tot=0; chips.forEach(c=>{ tot += cw(c[0]) + 20; });
  let cx = 160 + (1600 - (tot-20))/2;
  chips.forEach((c,i)=>{
    const w = cw(c[0]);
    R(s,{x:cx,y:690,w:w,h:CH,r:38,fill:'FFFFFF',line:GREEN,lw:3,name:`ch-${i}-b`});
    ICON(s,c[1],cx+26,690+(CH-38)/2,38,`ch-${i}-i`);
    T(s,c[0],{x:cx+76,y:710,w:w-96,h:44,size:30,color:DEEP,margin:0,name:`ch-${i}-t`});
    cx += w + 20;
  });
}

// ===================== 15 시연 =====================
{
  // 시연은 휴대폰 미러링으로 한다. 장표는 넘어가기 직전에만 뜨므로 제목과 휴대폰 테두리만 둔다.
  // 구간 여는 장(막 장)은 두지 않는다 - 3구간에만 있으면 그 장만 튄다(2026-09-27).
  // 막별 상세 동선은 대본 §14에 있다.
  const s = page('03 · 시연','시연',15);
  R(s,{x:810,y:320,w:300,h:560,r:48,fill:'FFFFFF',line:INK,lw:6});
  R(s,{x:915,y:346,w:90,h:18,r:9,fill:INK,line:INK,lw:1});
}

// ===================== 16 선착순의 구멍 =====================
{
  // 제목이 문제, 처음 화면이 문제 상태(1 · 2 · 3 · 4 줄), 한 번 누르면 해결이 뜬다(anim.py mo-*).
  // 해결 = 독점을 막는 규칙 셋 - 고치면 맨 뒤(AP-REG-004, 곡선) · 만료는 길어야 24시간(AP-REG-003) ·
  // 한 사람이 한 공연에 진행 중인 조건은 하나(AP-REG-010). 24시간은 「최대」다(2026-09-28).
  // 곡선은 베지어 한 줄 + 선 끝 화살표 - 선분을 이어 붙이면 PowerPoint에서 이음매가 깨진다.
  const s = page('04 · 문제 해결 · 자동구매','먼저 건 사람이 계속 1등이다',16);
  T(s,'먼저 건 순서',{x:160,y:420,w:400,h:44,size:30,color:MUTE});
  ['1','2','3','4'].forEach((t,i)=>{
    const x = 160 + i*290;
    R(s,{x:x,y:590,w:240,h:150,r:18,fill:'FFFFFF',line:DEEP,lw:5});
    T(s,t,{x:x,y:635,w:240,h:70,size:48,color:INK,align:'center'});
  });
  T(s,'···',{x:1275,y:630,w:120,h:70,size:48,color:'767E77',align:'center'});
  // ---- 클릭: 2번이 빠져 맨 뒤로, 규칙 둘
  R(s,{x:450,y:590,w:240,h:150,r:18,fill:'FFFFFF',line:'A8B0A8',lw:5,name:'mo-2g'});
  T(s,'2',{x:450,y:635,w:240,h:70,size:48,color:'767E77',align:'center',name:'mo-2gt'});
  POLY(s,[[590,580],[1520,580,[760,450,1350,450]]],GREEN,5,'mo-arc',{endArrowType:'triangle'});
  T(s,'고치면 → 맨 뒤',{x:660,y:396,w:600,h:50,size:36,color:DEEP,align:'center',name:'mo-arct'});
  R(s,{x:1400,y:590,w:240,h:150,r:18,fill:'FFFFFF',line:GREEN,lw:6,name:'mo-end'});
  T(s,'2',{x:1400,y:635,w:240,h:70,size:48,color:DEEP,align:'center',name:'mo-endt'});
  [['hourglass','길어야 24시간'],['person','한 공연에 하나만']].forEach(([ic,t],i)=>{
    const x = 160+(1110-800)/2 + i*420;
    ICON(s,ic,x,762,40,'mo-r'+i+'i');
    T(s,t,{x:x+52,y:762,w:340,h:46,size:32,color:WARN,name:'mo-r'+i+'t'});
  });
}

// ===================== 17 자동구매 에스크로 =====================
{
  // 제목이 문제 - 자동구매는 구매자가 매물을 보기도 전에 결제된다. 처음 화면은 결제와 정산 사이가 빈칸(?)이고,
  // 한 번 누르면 빈칸에 에스크로가 들어오고 분쟁 줄이 뜬다(anim.py es-*). 「바로 판매자에게 간다」를 문제
  // 상태로 그리지 않는다 - 그런 구조였던 적이 없다.
  // 누가 대금을 쥐는지(PG · 플랫폼)는 장표에 쓰지 않는다 - 구현은 플랫폼 정산계좌에서 정산을 미루는
  // 논리적 에스크로라 「보관」이라 쓰면 결제대금예치 질문을 부른다. 정본 17절 참고.
  // 정산은 공연 시작 +24시간 전에는 나가지 않고(ESCROW-STATE-009), 그 전의 분쟁은 정산을 멈춘다(ESCROW-STATE-006).
  const s = page('04 · 문제 해결 · 자동구매','보기도 전에 결제된다',17);
  // 작은 줄은 이 장의 요점만 - 에스크로(아직 안 간다)와 정산 시점. 「조건이 맞는 순간」은 14장이 이미
  // 보였고 「누르거나 자동으로」는 대본으로 말한다(2026-09-28).
  const st=[['zap','자동결제',''],null,
            ['receipt','구매확정',''],
            ['ticket2','판매자 정산','공연 시작 +24시간 뒤']];
  st.forEach((c,i)=>{
    const x = 160 + i*420;
    if(i<3) T(s,'→',{x:x+340,y:522,w:80,h:56,size:40,color:GREEN,align:'center'});
    if(!c){
      R(s,{x:x,y:440,w:340,h:220,r:22,fill:'FFFFFF',line:'A8B0A8',lw:4,dash:true});
      T(s,'?',{x:x,y:500,w:340,h:100,size:80,color:'A8B0A8',align:'center'});
      // ---- 클릭: 에스크로
      R(s,{x:x,y:440,w:340,h:220,r:22,fill:'FFFFFF',line:GREEN,lw:6,name:'es-b'});
      ICON(s,'shield',x+140,468,60,'es-i');
      T(s,'에스크로',{x:x,y:546,w:340,h:50,size:36,color:DEEP,align:'center',name:'es-t'});
      T(s,'판매자에게 아직 안 간다',{x:x,y:604,w:340,h:36,size:24,bold:false,color:MUTE,align:'center',name:'es-s'});
      return;
    }
    R(s,{x:x,y:440,w:340,h:220,r:22,fill:'FFFFFF',line:LINE,lw:3});
    ICON(s,c[0],x+140,468,60);
    T(s,c[1],{x:x,y:546,w:340,h:50,size:36,color:INK,align:'center'});
    if(c[2]) T(s,c[2],{x:x,y:604,w:340,h:36,size:24,bold:false,color:MUTE,align:'center'});
  });
  R(s,{x:160,y:710,w:1600,h:110,r:22,fill:'FFFFFF',line:WARN,lw:3,name:'es-db'});
  ICON(s,'scaleW',200,737,56,'es-di');
  T(s,[{text:'그 사이 문제가 생기면  ',options:{color:INK}},
       {text:'분쟁 → 정산이 멈춘다 → 인정되면 카드 결제 취소',options:{color:WARN}}],
    {x:280,y:744,w:1440,h:46,size:32,name:'es-dt'});
}

// ===================== 18 분위기로 물어도 찾는다 =====================
{
  // 16장과 같은 문장을 따라 내려간다 - 조건으로 먼저 거르고(SRCH-BOT-022), 남은 공연 안에서만 줄거리로 고른다.
  // 예전 판은 문장을 「이야기 | 연극」으로 쪼개 오른쪽 → 왼쪽으로 읽혀 눈이 되돌아갔다(2026-09-27). 위 → 아래 한 줄이다.
  // 결과 「이끼숲」은 개발 서버 DB 근거다: 판매 중 88,000원 · 줄거리(멸망한 미래 · 친구의 죽음 · 슬픔을 지우는 알약),
  // 평가 세트 T09 정답. 챗봇 응답으로는 확인하지 않았다. 수치(채움률 · 적중률)는 올리지 않는다.
  // 제목이 문제 - 처음 화면은 문장(분위기 부분이 빨강)과 ① 조건 줄뿐이다. 조건 줄에 그 칸이 없는 게 문제다.
  // 한 번 누르면 ② 줄거리로 고른다 → 결과 → 줄거리를 어디서 모았나가 뜬다(anim.py rg-*).
  const s = page('04 · 문제 해결 · 검색 챗봇','분위기로는 찾을 칸이 없다',18);
  R(s,{x:160,y:346,w:1600,h:100,r:22,fill:'FFFFFF',line:DEEP,lw:4});
  T(s,[{text:'“'},{text:'처절하면서 슬픈',options:{color:WARN}},{text:' 뮤지컬, 10만 원 이하로”'}],{x:200,y:372,w:1520,h:50,size:38});
  const chip=(x,y,t,c,n)=>{ const w=70+t.replace(/[ ,·]/g,'').length*28+(t.match(/[ ,·]/g)||[]).length*10;
    R(s,{x:x,y:y,w:w,h:62,r:31,fill:'FFFFFF',line:c,lw:3,name:n&&n+'b'});
    T(s,t,{x:x,y:y+13,w:w,h:38,size:27,color:DEEP,align:'center',name:n&&n+'t'}); return x+w+16; };
  const arrow=(y,n)=>T(s,'↓',{x:160,y:y,w:520,h:46,size:36,color:GREEN,align:'center',name:n});
  arrow(452);
  // ① 조건으로 거른다
  R(s,{x:160,y:502,w:1600,h:116,r:22,fill:'FFFFFF',line:LINE,lw:3});
  // 아이콘은 뺐다 - 「거른다 · 고른다」 글자가 이미 뜻을 말한다(2026-09-28).
  T(s,'조건으로 거른다',{x:200,y:532,w:420,h:52,size:36});
  let cx=760; ['장르 뮤지컬','장당 100,000원 이하','매물 있음'].forEach(t=>{ cx=chip(cx,529,t,GREEN); });
  // ---- 클릭
  arrow(624,'rg-a1');
  // ② 줄거리로 고른다
  R(s,{x:160,y:674,w:1600,h:116,r:22,fill:'FFFFFF',line:GREEN,lw:6,name:'rg-b'});
  T(s,'줄거리로 고른다',{x:200,y:704,w:420,h:52,size:36,color:DEEP,name:'rg-t'});
  cx=chip(760,701,'주제 · 처절하면서 슬픈',GREEN,'rg-c');
  arrow(796,'rg-a2');
  // 결과 - 줄거리를 어디서 모았고 어떻게 고르는지는 19장이 보인다(중복이라 뺐다, 2026-09-28)
  R(s,{x:220,y:848,w:400,h:78,r:39,fill:'FFFFFF',line:GREEN,lw:4,name:'rg-rb'});
  T(s,'뮤지컬 이끼숲',{x:220,y:865,w:400,h:44,size:32,color:DEEP,align:'center',name:'rg-rt'});
}

// ===================== 19 소개 이미지에서 검색까지 =====================
{
  // 18장이 말한 「줄거리로 고른다」가 어떻게 가능한지 - 줄거리 수집 → 전처리 → 임베딩 → 재정렬.
  // 단계마다 설명 대신 그 단계의 결과물을 보인다. 예시는 이끼숲(개발 서버 DB의 실제 줄거리).
  // ① KOPIS 소개 이미지 OCR + 공개 줄거리(나무위키) ② 안내 · 예매 문구를 버리고 줄거리 / 소개 / 제목 · 출연진으로
  // 나눈다(synopsis_kind) ③ 「제목 (장르). 줄거리」를 text-embedding-3-large로 3,072개 숫자로(SynopsisEmbeddingJob)
  // ④ 조건으로 거른 후보에서 gpt-5.4-mini가 고르고 근거 구절(15자 안쪽)을 서버가 대조(ThemeResolver · quotes).
  // 벡터 숫자는 모양을 보이려는 예시다. 실패한 시도(제목 매칭 · 태그 · HyDE)는 올리지 않는다(2026-09-28).
  // 한 번 누르면 왼쪽부터 한 단계씩 뜬다(anim.py pp-*).
  const s = page('04 · 문제 해결 · 검색 챗봇','소개 이미지에서 검색까지',19);
  const st=['줄거리 수집','전처리','임베딩','재정렬'];
  st.forEach((t,i)=>{
    const x=160+i*410, g=i===3, n='pp'+i;
    s.addShape(pres.ShapeType.ellipse,{x:P(x),y:P(382),w:P(48),h:P(48),fill:{color:g?GREEN:INK},line:{color:g?GREEN:INK,width:0.5},objectName:n+'-n'});
    T(s,String(i+1),{x:x,y:390,w:48,h:34,size:24,color:'FFFFFF',align:'center',name:n+'-nt'});
    T(s,t,{x:x+64,y:382,w:300,h:50,size:36,color:g?DEEP:INK,name:n+'-h'});
    if(i) T(s,'→',{x:x-44,y:580,w:44,h:56,size:36,color:GREEN,align:'center',name:n+'-a'});
    R(s,{x:x,y:460,w:370,h:340,r:22,fill:'FFFFFF',line:g?GREEN:LINE,lw:g?6:3,name:n+'-c'});
  });
  // ① 소개 이미지(모양만) - 공연 소개 이미지 안에 줄거리가 글자로 박혀 있다
  const x0=160;
  R(s,{x:x0+60,y:492,w:250,h:210,r:10,fill:'EEF0EE',line:'EEF0EE',lw:1,name:'pp0-img'});
  [[530,170],[560,210],[590,190],[620,150],[650,200]].forEach(([y,w],k)=>BAR(s,{x:x0+90,y:y,w:w,h:10,c:'C6CBC4',name:'pp0-l'+k}));
  T(s,'소개 이미지 · 공개 줄거리',{x:x0,y:732,w:370,h:36,size:24,bold:false,color:MUTE,align:'center',name:'pp0-s'});
  // ② 줄거리만 남긴 글자
  const x1=570;
  T(s,'“지상이 멸망한 미래,\n인류는 깊은 땅속에\n거대한 계획도시를\n세웠다 …”',{x:x1+30,y:490,w:310,h:200,size:28,bold:false,color:INK,lh:1.4,name:'pp1-q'});
  T(s,'안내 · 예매 문구는 버린다',{x:x1,y:732,w:370,h:36,size:24,bold:false,color:MUTE,align:'center',name:'pp1-s'});
  // ③ 숫자 벡터(예시)
  const x2=980;
  T(s,'[ 0.12,\n −0.08,\n  0.31,\n  … ]',{x:x2+60,y:490,w:250,h:200,size:34,bold:false,color:INK,lh:1.3,extra:{fontFace:'Courier New'},name:'pp2-v'});
  T(s,'뜻을 숫자 3,072개로',{x:x2,y:732,w:370,h:36,size:24,bold:false,color:MUTE,align:'center',name:'pp2-s'});
  // ④ 고른 공연과 근거
  const x3=1390;
  T(s,'뮤지컬 이끼숲',{x:x3,y:530,w:370,h:60,size:40,color:DEEP,align:'center',name:'pp3-r'});
  T(s,'근거 “슬픔과 질문을 지워주는”',{x:x3+20,y:610,w:330,h:70,size:24,bold:false,color:INK,align:'center',lh:1.3,name:'pp3-q'});
  T(s,'근거 문장은 서버가 대조',{x:x3,y:732,w:370,h:36,size:24,bold:false,color:MUTE,align:'center',name:'pp3-s'});
}

// ===================== 20 팀 구성 =====================
{
  const s = page('','팀 구성',20);
  // 사진은 team/*.jpg (icons.js 처럼 미리 3:4로 잘라 둔 것). 글자 동그라미보다 낫다.
  const team=[['baeyongho','배용호','INFRA · AI · 팀장'],['choiminseo','최민서','BACKEND'],
              ['ohseungju','오승주','BACKEND'],['jangwoochang','장우창','FRONTEND'],
              ['hasuyeon','하수연','FRONTEND'],['jeonjuhyun','전주현','FRONTEND']];
  const cw = 1600/6, pw = 216, ph = 288;   // 3:4
  team.forEach((t,i)=>{
    const cx = 160 + cw*i + cw/2;
    R(s,{x:cx-pw/2-7,y:353,w:pw+14,h:ph+14,r:20,fill:'FFFFFF',line:INK,lw:4});
    s.addImage({ path: path.join(DIR,'team',t[0]+'.jpg'),
                 x:P(cx-pw/2), y:P(360), w:P(pw), h:P(ph), rounding:false });
    T(s,t[1],{x:cx-cw/2,y:690,w:cw,h:50,size:36,align:'center'});
    T(s,t[2],{x:cx-cw/2,y:744,w:cw,h:36,size:22,bold:false,color:MUTE,align:'center'});
  });
}

// ===================== 21 마무리 =====================
{
  const s = dark(null);
  R(s,{x:108,y:336,w:1704,h:409,r:22,fill:null,line:'FFFFFF',lw:5});
  s.addText([{text:'KET',options:{color:'FFFFFF'}},{text:'IT',options:{color:GREEN}}],
    {x:P(168),y:P(392),w:P(400),h:P(44),fontFace:F,fontSize:S(30),bold:true,margin:0,isTextBox:true});
  T(s,'감사합니다',{x:168,y:446,w:900,h:130,size:92,color:'FFFFFF'});
  T(s,'KETIT · SSAFY B105 특화 프로젝트',{x:168,y:596,w:900,h:44,size:30,bold:false,color:'CFD3CC'});
  T(s,'NO. 20260928-B105',{x:168,y:648,w:600,h:36,size:22,bold:false,color:'8B918D'});
  LN(s,1355,418,1355,668,'FFFFFF',3,true);
  T(s,'Q & A',{x:1400,y:470,w:375,h:100,size:68,color:'FFFFFF',align:'center'});
  T(s,'B105',{x:1400,y:586,w:375,h:50,size:30,color:FAINT,align:'center'});
}

// ===================== 22 백업 비교표 =====================
{
  const s = page('백업 · 질문이 나오면','기존 플랫폼에 없는 것','백업');
  const rows=[['에스크로',1,1],['회차 · 좌석 단위',1,1],['새 매물 알림',1,1],
              ['정가 상한',0,1],['조건 걸면 알아서 결제',0,1],['더치옥션',0,1],['말로 검색',0,1]];
  const C1=1080, C2=1500, CW2=280;
  T(s,'티켓베이',{x:C1,y:352,w:CW2,h:46,size:32,color:MUTE,align:'center'});
  T(s,'KETIT',{x:C2,y:352,w:CW2,h:46,size:32,color:DEEP,align:'center'});
  BAR(s,{x:C2-40,y:420,w:6,h:520,c:GREEN});
  BAR(s,{x:C2+CW2+34,y:420,w:6,h:520,c:GREEN});
  rows.forEach((r,i)=>{
    const y = 430 + i*72;
    T(s,r[0],{x:160,y:y,w:800,h:50,size:36,color: i<3?MUTE:INK});
    // 있음은 점, 없음은 ✕. 티켓베이 쪽 점은 회색 - 빈 원은 「일부?」로 읽혀 뜻이 안 섰다.
    if(r[1]) s.addShape(pres.ShapeType.ellipse,{x:P(C1+CW2/2-17),y:P(y+6),w:P(34),h:P(34),
      fill:{color:'B8BEB9'},line:{color:'B8BEB9',width:0.5}});
    else T(s,'✕',{x:C1,y:y+2,w:CW2,h:46,size:34,color:'C3C9C5',align:'center'});
    s.addShape(pres.ShapeType.ellipse,{x:P(C2+CW2/2-17),y:P(y+6),w:P(34),h:P(34),
      fill:{color:GREEN},line:{color:GREEN,width:0.5}});
    if(i===2) BAR(s,{x:160,y:y+62,w:1600,h:3,c:INK});
  });
}

// ===================== 백업 암표방지법 =====================
{
  const s = page('백업 · 질문이 나오면','2026.08.28 암표방지법','백업');
  ICON(s,'scale',160,340,64);
  T(s,'공연법 제4조의2 ① 2호',{x:246,y:346,w:900,h:52,size:38});
  T(s,'구입가를 넘겨 되파는 행위를 금지한다',{x:246,y:404,w:1200,h:46,size:32,bold:false,color:MUTE});

  BAR(s,{x:160,y:492,w:1600,h:3,c:LINE});

  const rows=[
    ['시행일','2026-08-28','법률 제21397호 · 공포 2026-02-27\n시행령도 같은 날(공포 2026-08-25)'],
    ['과징금','판매금액의 50배 이하','제4조의4 ① · 배수는 시행령 [별표 1]이\n금액 구간과 매수로 2~50배를 매긴다'],
    ['대상','공연 · 스포츠','국민체육진흥법 제6조의2도 같은 날 같은 문구\n영화는 빠져 있다']
  ];
  rows.forEach((r,i)=>{
    const y = 528 + i*118;
    T(s,r[0],{x:160,y:y,w:220,h:46,size:30,color:MUTE});
    T(s,r[1],{x:400,y:y-4,w:560,h:54,size:38,color:DEEP});
    T(s,r[2],{x:1000,y:y-2,w:760,h:80,size:24,bold:false,color:MUTE,lh:1.35});
    if(i<2) BAR(s,{x:160,y:y+86,w:1600,h:2,c:'EDEFEC'});
  });

  T(s,'더치옥션은 시작가에서 내려가기만 한다 — 시작가 하나만 정가 아래로 막으면\n그 뒤 어느 시점의 가격도 정가를 넘을 수 없다 (LIST-PRICE-002)',
    {x:160,y:886,w:1600,h:80,size:26,bold:false,color:INK,lh:1.4});
}

pres.writeFile({ fileName: path.join(DIR, process.env.KETIT_OUT || 'KETIT-최종발표.pptx') })
  .then(f=>console.log('WROTE', f));
