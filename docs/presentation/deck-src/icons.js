// 아이콘을 PNG로 굽는다. gen.js는 구워진 파일만 쓴다 —
// 그래야 덱을 다시 뽑을 때 react/sharp가 없어도 된다.
//
//   npm i react react-dom react-icons sharp   (한 번만)
//   node icons.js                             -> icons/*.png
const fs = require('fs'), path = require('path');
const ReactDOMServer = require('react-dom/server');
const React = require('react');
const sharp = require('sharp');
const Lu = require('react-icons/lu');

const INK = '#151816', DEEP = '#0B5D3B', MUTE = '#646C66', WARN = '#B0392F';

// 파일이름: [아이콘, 색]
const WANT = {
  'refresh':  ['LuRefreshCw',      INK],   // 09 새로고침
  'arrowdn':  ['LuArrowDown',      INK],   // 10 가격 인하 - 새로고침과 같은 검정(티켓베이 카드)
  'card':     ['LuCreditCard',     MUTE],  // 11 ① 카드 등록
  'sliders':  ['LuSlidersHorizontal', MUTE], // 11 ② 조건
  'target':   ['LuTarget',         DEEP],  // 11 ③ 지켜본다
  'zap':      ['LuZap',            DEEP],  // 11 ④ 결제
  'receipt':  ['LuReceiptText',    DEEP],  // 11 ⑤ 정산
  'clock':    ['LuClock',          DEEP],  // 12 인하 시점
  'calendar': ['LuCalendarDays',   DEEP],  // 13 날짜
  'clock2':   ['LuClock',          DEEP],  // 13 시간
  'ticket':   ['LuTicket',         DEEP],  // 13 장르
  'seat':     ['LuArmchair',       DEEP],  // 13 좌석
  'sort':     ['LuArrowDownWideNarrow', DEEP], // 13 정렬
  'phone':    ['LuSmartphone',     MUTE],  // 08 중고품
  'ticket2':  ['LuTicket',         DEEP],  // 08 티켓
  'scale':    ['LuScale',          INK],   // 백업 암표방지법
  'shield':   ['LuShieldCheck',    DEEP],  // 16 KETIT 보관
  'hourglass':['LuHourglass',      WARN],  // 15 24시간 만료
  'person':   ['LuUserRound',      WARN],  // 16 한 공연에 하나만
  'scaleW':   ['LuScale',          WARN],  // 16 분쟁
  'image':    ['LuImage',          MUTE],  // 17 소개 이미지
  'won':      ['LuBanknote',       DEEP],  // 14 가격 칩
  'drama':    ['LuDrama',          DEEP],  // 14 주제 칩
  'filter':   ['LuFilter',         DEEP],  // 18 ② 조건으로 거르기
};

const OUT = path.join(__dirname, 'icons');
fs.mkdirSync(OUT, { recursive: true });

(async () => {
  for (const [name, [comp, color]] of Object.entries(WANT)) {
    const Icon = Lu[comp];
    if (!Icon) throw new Error(`react-icons/lu 에 ${comp} 가 없다`);
    // strokeWidth 를 올려야 축소했을 때 선이 사라지지 않는다
    const svg = ReactDOMServer.renderToStaticMarkup(
      React.createElement(Icon, { color, size: 256, strokeWidth: 2.2 }));
    const file = path.join(OUT, `${name}.png`);
    await sharp(Buffer.from(svg)).resize(256, 256).png().toFile(file);
    console.log('  ', path.relative(__dirname, file));
  }
  console.log(`아이콘 ${Object.keys(WANT).length}개`);
})();
