#!/usr/bin/env python3
"""시연 동선 페이지를 만든다.

  python3 build.py            -> index.html      (shots/ 를 옆에 두고 쓴다)
  python3 build.py --inline   -> 시연동선.html   (그림까지 한 파일. 아무한테나 보낼 수 있다)

BEATS 한 줄이 화면 한 장이다. 순서를 바꾸려면 줄을 옮기면 된다.
  (파일, 제목, 왜 여기로 왔나, [기능칩...], 핵심, 경고)
    파일  None 이면 아직 못 찍은 화면(점선 자리)
    핵심  '챗봇' | '자동구매' | '더치옥션' | '' — 이 셋이 이야기의 뼈대다
    경고  이어지지 않는 자리. 녹화 때 다시 찍어야 하는 이유
TURN 은 사람이 바뀌거나 시간이 건너뛰는 자리에 끼우는 한 줄이다.
"""
import base64, html, re, sys
from pathlib import Path

D = Path(__file__).resolve().parent

TURN = 'TURN'

BEATS = [
 ('30-home.png', '앱을 켠다',
  '보고 싶은 공연이 있다. 홈 맨 위에서 임박 공연이 카운트다운으로 돈다.',
  ['홈', '임박 공연'], '', ''),
 ('31-dutch-list.png', '값이 내려가는 티켓이 따로 있다',
  '홈의 「자동인하 티켓 · 전체보기」를 누른다. 98% 인하, 최저가 도달 배지.',
  ['더치 목록'], '더치옥션', ''),
 ('13-search-empty.png', '직접 골라 보려 한다',
  '장르·날짜·좌석을 하나씩 눌러야 한다. 조건이 많아 손이 간다.',
  ['검색'], '', ''),
 ('13-chat-empty.png', '말로 묻는 쪽으로 옮긴다',
  '필터를 다 누르느니 문장으로 던진다.',
  ['챗봇'], '챗봇', ''),
 ('14-chat-typed.png', '문장 하나를 던진다',
  '“다음 주 주말 저녁 라이온킹 콘서트, 싼 순서로.” 없는 공연을 일부러 섞는다.',
  [], '챗봇', ''),
 ('15-chat-result.png', '없는 조건은 빼고 찾고, 뺐다고 말한다',
  '0건으로 끝내지 않는다. 걸린 조건은 칩으로 보이고 다른 공연을 권한다.',
  ['실제 모델 호출'], '챗봇', ''),
 ('40-perf-detail.png', '권한 공연으로 들어간다',
  '이 공연 매물 2건. 좌석 등급별 정가가 같이 있다.',
  ['공연 상세'], '', ''),
 ('41-wished.png', '지금은 못 산다 — 찜해 둔다',
  '값이 예산 위다. 계속 볼 거라는 표시만 남긴다.',
  ['찜'], '', ''),
 ('42-wishlist.png', '찜한 공연 · 최근 본 공연',
  '눈여겨본 공연이 한곳에 모인다.',
  ['찜 목록', '최근 본'], '', ''),
 ('43-ticket-detail.png', '매물 하나를 연다',
  '07에서 본 두 건 중 하나다. 안전결제 안내가 붙어 있지만 값이 예산 위다.',
  ['매물 상세', '에스크로 안내'], '', ''),
 ('44-negotiable.png', '이 매물은 제안이 된다',
  '「가격제안 3회 남음」. 사람에게 깎아 달라고 해 본다.',
  ['가격제안'], '',
  '「피노키오와 노풀자」 37,000원 매물이다. 녹화 때는 이하이 매물로 통일한다'),
 ('45-offer-sheet.png', '금액을 적어 보낸다',
  '1,000원 단위 · 수락되면 10분간 예약된다.',
  [], '', ''),
 ('46-offer-sent.png', '보냈다 — 수락 대기',
  '여기서 할 수 있는 게 없다. 판매자가 볼 때까지 기다린다.',
  [], '', ''),
 ('47-chat-list.png', '답을 기다리며 채팅으로 간다',
  '전체 · 판매 · 구매 · 안읽음으로 갈린다.',
  ['채팅'], '', ''),
 ('48-chat-room.png', '방은 열렸는데 답이 없다',
  '전달 방법을 맞추는 자리인데, 상대가 아직 안 봤다.',
  [], '', '다른 거래의 방이다. 제안 보낸 매물과 이어지게 다시 찍는다'),

 (TURN, '사람에게 부탁하면 답을 기다려야 한다', '그래서 기다리지 않는 쪽으로 간다 — 조건을 걸어두고 손을 뗀다.'),

 ('16-agent-from-chat.png', '자동구매를 건다',
  '가격이 맞으면 알아서 사도록 조건만 남긴다.',
  ['자동구매'], '자동구매',
  '챗봇의 「이 조건으로 걸기」로 들어와도 조건이 안 실린다'),
 ('17-agent-search.png', '공연을 고른다',
  '자동구매는 공연 1건을 지정한다.',
  [], '자동구매', ''),
 ('18-agent-filled.png', '얼마까지 살지 정한다',
  '장당 최대가격 146,000 · 매수 · 좌석 조건 · 만료 시각.',
  ['조건 등록'], '자동구매', ''),
 ('19-agent-card.png', '결제할 카드를 고른다',
  '사람이 안 보는 사이에 결제되니 카드를 미리 맡긴다.',
  ['결제수단'], '', ''),
 ('22-agent-newcard.png', '등록 직전',
  '“조건 충족 매물 발견 즉시 등록 카드로 자동 승인.”',
  [], '', ''),
 ('49-agents.png', '걸어두고 손을 뗀다',
  '진행 중 · 이전 기록. 여기서 화면을 끈다.',
  ['자동구매 목록'], '자동구매', ''),

 (TURN, '구매자는 이제 앱을 보지 않는다', '그 사이 반대편에서 매물이 올라온다.'),

 ('ticket.png', '갑자기 못 가게 된 티켓',
  '이하이 · 10/3(토) 19:00 · VIP 1층 A구역 3열 12번 · 정가 176,000원.',
  [], '', 'WIDE'),
 ('01-sell.png', '팔러 들어간다',
  '공연·회차부터 좌석·정가까지 손으로 치면 여덟 칸이다.',
  ['매물 등록'], '', ''),
 ('02-ocr-upload.png', '사진 한 장을 올린다',
  '치는 대신 찍은 걸 준다. 최대 1개 · 5MB.',
  ['파일 첨부'], '', ''),
 ('03-ocr-result.png', '여덟 칸이 한 번에 찬다',
  '읽은 값을 먼저 보여주고, 적용은 사람이 누른다.',
  ['OCR'], 'OCR', ''),
 ('04-step1-filled.png', '공연 · 회차가 채워졌다',
  '10/3(토) 19:00이 자동으로 골라져 있다.',
  [], '', ''),
 ('05-step2-seat.png', '좌석도 채워져 있다',
  '등급이 그 공연의 등급표와 대조된다.',
  [], '', ''),
 ('06-step3-price.png', '얼마에 내놓을지 고른다',
  '일반 판매냐 자동인하냐. 전달 방법도 여기서.',
  ['전달 방법'], '', ''),
 ('08-over-face-typed.png', '정가를 넘기려다 막힌다',
  '서버에 묻기도 전에 화면이 막는다. 중고 티켓이 암표가 되지 않는 자리.',
  ['정가 상한'], '', ''),
 ('10-dutch-ok.png', '얼마까지 내릴지 모르겠다 — 자동인하로',
  '시작가와 최저가만 정하면 나머지는 시간이 내린다.',
  ['자동인하 설정'], '더치옥션',
  '176,000 → 136,000 · 10분 간격. 지금 대본은 141,000 · 1분이다'),
 ('11-step4-confirm.png', '수수료와 받을 돈까지 보고 올린다',
  '내려가는 모양을 미리 보여준다.',
  [], '', ''),
 ('12-registered.png', '등록 완료 — 시계가 출발한다',
  '판매 관리에 「다음 166,000원 · 00:09:58」.',
  ['내 매물'], '더치옥션',
  '10분 간격이라 카운트다운이 09:58이다'),
 ('52-my-listings.png', '값은 계속 내려간다',
  '176,000에서 출발해 146,000까지 왔다.',
  [], '더치옥션',
  '최저가가 옛 값(136,000)이다'),

 (None, '조건에 닿는 순간',
  '146,000이 구매자 상한과 같아진다. 서버가 잡아 등록된 카드로 승인한다.',
  ['매칭', '자동결제'], '자동구매', '매물 화면에서 값이 바뀌고 결제되는 장면'),

 (TURN, '구매자는 이 장면을 보지 않았다', '알림으로 결과만 받는다.'),

 (None, '잠금화면에 뜬다',
  '화면을 잠근 채로 알림이 오는 게 핵심이다.',
  ['웹 푸시'], '', '실물 휴대폰으로 촬영해야 한다'),
 ('32-notifications.png', '알림함에 쌓여 있다',
  '결제 완료 · 주문 생성.',
  ['알림함'], '', ''),
 ('33-purchases.png', '구매 관리에 주문이 있다',
  '진행 중 · 지난 거래 · 가격제안이 한 화면에.',
  ['구매내역'], '', ''),
 ('34-order-detail.png', '주문 상세로 들어간다',
  '주문 채팅 · 수령 확인 · 문제 신고.',
  ['에스크로'], '', ''),
 ('35-confirm.png', '티켓을 받았는지 묻는다',
  '“실제로 전달받은 경우에만.”',
  [], '', ''),
 ('36-received.png', '받았다고 눌러도 아직 끝이 아니다',
  '“아직 구매확정은 아니에요.” 문제를 걸 시간이 남아 있다.',
  [], '', ''),
 ('37-confirm-sheet.png', '구매를 확정한다',
  '되돌릴 수 없다. 확정 뒤에 정산이 나간다.',
  [], '', ''),
 ('38-confirmed.png', '확정됐다 — 다음 할 일이 그 자리에 뜬다',
  '찾아 들어갈 필요 없이 「리뷰 작성」이 나온다.',
  [], '', ''),
 ('53-review-filled.png', '리뷰를 쓴다',
  '평점은 필수, 쓰고 나면 고치거나 지울 수 없다.',
  ['리뷰'], '', ''),
 ('54-review-done.png', '판매자 평점에 반영된다',
  '5/5 · Encore Vibe 55/100.',
  [], '', ''),

 (TURN, '거래가 끝나면 한곳으로 모인다', '따로 찾아다니지 않아도 MY가 받는다.'),

 ('50-my.png', 'MY',
  '거래 현황 · 등록 카드 · 정산 계좌 · 제재 이력.',
  ['MY', '결제·정산'], '', ''),
 ('51-points.png', '포인트',
  '판매취소 보상으로 쌓이고 구매에 쓰이고 환불되면 되돌아온다.',
  ['포인트'], '', ''),
]

NOTES = [
 ('warn', '더치 간격에 1분 옵션이 없다',
  '고를 수 있는 것은 10분·30분·1시간·3시간·하루뿐이다(<code>ListingEditor.tsx:32</code> 하드코딩). '
  '명세는 <code>stepIntervalMin &gt;= 1</code>만 요구하고 백엔드도 1분을 받는다 — 프론트 한 줄이다. '
  '열지 않으면 「하락 세 번」을 포기해야 한다.'),
 ('warn', '「이 조건으로 자동구매 걸기」가 조건을 안 싣는다',
  '챗봇에서 눌러도 공연이 비어 있고 세부 조건은 “제한 없음”이다. 자동구매는 공연 1건을 지정하는 '
  '구조라 장르·날짜가 들어갈 자리가 없다. 의도인지 결함인지 확인이 필요하다.'),
 ('warn', '챗봇 안내 두 개가 어긋난다',
  '“VIP 말고”가 제외가 아니라 포함(<code>seatGrades:["VIP"]</code>)으로 잡히고, “주말”은 날짜로 '
  '정확히 반영해 놓고 “빼고 찾았다”고 말한다. 장표 예문은 이미 고쳤다.'),
 ('warn', '검색 결과에서 공연 상세로 가는 링크가 없다',
  '<code>/performances/:id</code>로 들어가는 길은 인기 순위·임박 공연·찜·최근 본, 넷뿐이다. '
  '팀원이 고치는 중이며 배포된 뒤에 다시 찍어야 한다.'),
 ('ok', '로컬 자동결제는 해결됐다',
  '시드 카드의 빌링키가 가짜였다. 앱으로 카드를 새로 등록하니 <code>agent DONE</code> · '
  '<code>payment SUCCEEDED</code> · 토스 <code>paymentKey</code> 발급까지 갔다. '
  '카드번호 <code>5327501112345675</code>, 절차는 <code>~/workspace/GETIT-LOCAL.md</code>.'),
 ('ok', '판매자 계좌는 구매확정에서 한 번 더 걸린다',
  '계좌 없는 판매자의 매물은 확정이 409 <code>SELLER_ACCOUNT_NOT_VERIFIED</code>로 끝난다. '
  '등록만 통과했다고 안심하면 안 된다.'),
]

KEY_ORDER = ['챗봇', '자동구매', '더치옥션', 'OCR']


def esc(t):
    return html.escape(t, quote=True)


def data_uri(name):
    b = (D / 'shots' / name).read_bytes()
    kind = 'jpeg' if name.lower().endswith(('.jpg', '.jpeg')) else 'png'
    return f'data:image/{kind};base64,' + base64.b64encode(b).decode()


def build(inline=False):
    beats, n = [], 0
    for b in BEATS:
        if b[0] == TURN:
            beats.append(('turn', b[1], b[2]))
        else:
            n += 1
            beats.append(('beat', n) + b)
    total = n

    # 기능 인덱스 — 어떤 기능이 몇 번째에 나오는지
    feat = {}
    for b in beats:
        if b[0] != 'beat':
            continue
        _, num, f, title, why, chips, key, warn = b
        for c in list(chips) + ([key] if key else []):
            v = feat.setdefault(c, [])
            if num not in v:
                v.append(num)

    out = []
    A = out.append
    A('<title>시연 화면 흐름</title>')
    A('<link rel="stylesheet" href="https://fonts.googleapis.com/css2?'
      'family=Noto+Sans+KR:wght@400;500;700;900&family=IBM+Plex+Mono:wght@400;600&display=swap">')
    A(CSS)
    A('<div class="wrap">')

    shot_n = sum(1 for b in beats if b[0] == 'beat' and b[2])
    miss_n = total - shot_n
    warn_n = sum(1 for b in beats if b[0] == 'beat' and b[7] and b[7] != 'WIDE')

    A(f'''<header class="top">
  <p class="eyebrow">KETIT · 최종발표 시연</p>
  <h1>시연 화면 흐름</h1>
  <p class="lede">한 사람이 앱을 켜서 리뷰를 쓸 때까지, 화면을 끊지 않고 이어 놓은 것이다.
    가운데서 파는 쪽으로 한 번 넘어가는데 그 자리도 왜 넘어가는지로 잇는다.
    <b>챗봇 · 자동구매 · 더치옥션</b>이 줄기이고 나머지 기능은 그 위에 얹힌다.</p>
  <div class="meta"><span>화면 {shot_n}장</span><span>빈 자리 {miss_n}</span>
    <span>다시 찍을 것 {warn_n}</span><span>기능 {len(feat)}개</span><span>2026-09-27</span></div>
</header>''')

    A('<section class="idx"><h2>어떤 기능이 어디서 나오나</h2><ul>')
    for k in KEY_ORDER:
        if k in feat:
            A(f'<li class="k"><b>{esc(k)}</b>'
              + ''.join(f'<a href="#b{i}">{i:02d}</a>' for i in feat[k]) + '</li>')
    for k in sorted(x for x in feat if x not in KEY_ORDER):
        A(f'<li><b>{esc(k)}</b>'
          + ''.join(f'<a href="#b{i}">{i:02d}</a>' for i in feat[k]) + '</li>')
    A('</ul></section>')

    A('<div class="grid">')
    for b in beats:
        if b[0] == 'turn':
            A(f'<div class="turn"><b>{esc(b[1])}</b><span>{esc(b[2])}</span></div>')
            continue
        _, num, f, title, why, chips, key, warn = b
        wide = warn == 'WIDE'
        note = '' if wide else warn
        cls = ['fig']
        if key:
            cls.append('key')
        if wide:
            cls.append('wide')
        if not f:
            cls.append('miss')
        A(f'<figure class="{" ".join(cls)}" id="b{num}">')
        if f:
            src = data_uri(f) if inline else f'shots/{f}'
            A(f'<div class="shot"><img src="{src}" alt="{esc(title)}" loading="lazy"></div>')
        else:
            A('<div class="shot"><b>아직 안 찍음</b></div>')
        A('<figcaption>')
        A(f'<span class="no">{num:02d}</span>')
        if key:
            A(f'<span class="keymark">{esc(key)}</span>')
        A(f'<span class="cap">{esc(title)}</span>')
        A(f'<span class="why">{esc(why)}</span>')
        if note:
            A(f'<span class="warn">{esc(note)}</span>')
        for c in chips:
            A(f'<span class="chip">{esc(c)}</span>')
        A('</figcaption></figure>')
    A('</div>')

    A('<section class="notes"><h2>녹화 전에 풀 것</h2>')
    for kind, t, p in NOTES:
        A(f'<div class="n {kind}"><b>{esc(t)}</b><p>{p}</p></div>')
    A('</section>')

    A('''<footer>
  <p>화면은 develop 최신 코드를 로컬에 띄워 직접 밟은 것이다. OCR과 챗봇은 SSAFY GMS 프록시로
    실제 모델을 호출했고 자동결제는 토스 실제 승인까지 갔다. 목업은 쓰지 않았다.</p>
  <p>순서와 값의 정본은 <code>docs/presentation/2026-09-28-final-content.md</code> §14다.
    어긋나면 그쪽이 이긴다.</p>
</footer>''')
    A('</div>')
    name = '시연동선.html' if inline else 'index.html'
    (D / name).write_text('\n'.join(out), encoding='utf-8')
    mb = (D / name).stat().st_size / 1e6
    print(f'{name} · 화면 {shot_n}장 · 빈 자리 {miss_n} · 다시 찍을 것 {warn_n} '
          f'· 기능 {len(feat)}개 · {mb:.1f}MB')


CSS = '''<style>
  :root{
    color-scheme:light;
    --paper:#F4F3EC; --card:#fff; --ink:#151816; --ink-2:#5c645d; --ink-3:#858c85;
    --deep:#0B5D3B; --green:#0EA668; --warn:#A8382E; --warn-bg:#FBF1EF;
    --line:#dedbcd; --line-2:#ebe8dd; --shell:#0B0B0B;
    --font:"Noto Sans KR",-apple-system,"Apple SD Gothic Neo",sans-serif;
    --mono:"IBM Plex Mono",ui-monospace,SFMono-Regular,Menlo,monospace;
  }
  @media (prefers-color-scheme:dark){
    :root:not([data-theme="light"]){
      color-scheme:dark;
      --paper:#101208; --card:#191c15; --ink:#ece9dd; --ink-2:#9aa396; --ink-3:#7d857b;
      --deep:#6fcb9b; --green:#2fbe80; --warn:#e08174; --warn-bg:#241a18;
      --line:#2a2e26; --line-2:#22261f; --shell:#000;
    }
  }
  :root[data-theme="dark"]{
    color-scheme:dark;
    --paper:#101208; --card:#191c15; --ink:#ece9dd; --ink-2:#9aa396; --ink-3:#7d857b;
    --deep:#6fcb9b; --green:#2fbe80; --warn:#e08174; --warn-bg:#241a18;
    --line:#2a2e26; --line-2:#22261f; --shell:#000;
  }

  body{ background:var(--paper); color:var(--ink); font-family:var(--font);
        font-size:14px; line-height:1.6; }
  .wrap{ max-width:1320px; margin-inline:auto; padding-inline:20px; padding-block:0 0; }
  h1,h2{ text-wrap:balance; }
  code{ font-family:var(--mono); font-size:.88em; background:var(--line-2);
        border-radius:4px; padding:1px 5px; }

  header.top{ padding-block:44px 22px; border-bottom:3px solid var(--deep); }
  .eyebrow{ font-family:var(--mono); font-size:11px; letter-spacing:.2em;
            text-transform:uppercase; color:var(--ink-3); margin:0 0 10px; }
  h1{ font-size:clamp(28px,5vw,42px); line-height:1.12; font-weight:900;
      letter-spacing:-.035em; margin:0 0 12px; }
  .lede{ margin:0; color:var(--ink-2); max-width:62ch; font-size:15.5px; }
  .lede b{ color:var(--ink); }
  .meta{ margin-top:18px; display:flex; flex-wrap:wrap; gap:7px;
         font-family:var(--mono); font-size:11px; font-variant-numeric:tabular-nums; }
  .meta span{ border:1.5px solid var(--line); border-radius:999px;
              padding:4px 11px; color:var(--ink-2); background:var(--card); }

  .idx{ margin-block:30px 6px; }
  .idx h2{ font-size:13px; font-family:var(--mono); letter-spacing:.14em;
           text-transform:uppercase; color:var(--ink-3); font-weight:600; margin:0 0 12px; }
  .idx ul{ list-style:none; margin:0; padding:0; display:grid;
           grid-template-columns:repeat(auto-fill,minmax(216px,1fr)); gap:6px 18px; }
  .idx li{ display:flex; align-items:baseline; gap:6px; flex-wrap:wrap;
           border-bottom:1px solid var(--line-2); padding-block:5px; }
  .idx li b{ font-size:13.5px; font-weight:500; color:var(--ink-2); margin-right:auto; }
  .idx li.k b{ color:var(--deep); font-weight:800; }
  .idx a{ font-family:var(--mono); font-size:11px; font-variant-numeric:tabular-nums;
          color:var(--ink-3); text-decoration:none; border:1px solid var(--line);
          border-radius:5px; padding:1px 5px; }
  .idx a:hover,.idx a:focus-visible{ color:var(--deep); border-color:var(--deep); }

  .grid{ display:grid; grid-template-columns:repeat(auto-fill,minmax(212px,1fr));
         gap:26px 18px; margin-block:26px 0; align-items:start; }

  .turn{ grid-column:1/-1; display:flex; align-items:baseline; gap:14px; flex-wrap:wrap;
         margin-block:14px 2px; padding:14px 18px; border-radius:14px;
         background:var(--card); border:1px solid var(--line);
         border-left:5px solid var(--deep); }
  .turn b{ font-size:17px; letter-spacing:-.02em; }
  .turn span{ color:var(--ink-2); font-size:14px; }

  figure.fig{ margin:0; }
  .shot{ background:var(--shell); border-radius:15px; padding:6px;
         box-shadow:0 5px 16px rgba(0,0,0,.13); }
  .shot img{ display:block; width:100%; max-width:100%; border-radius:10px; }
  .miss .shot{ background:none; box-shadow:none; padding:0; border:2.5px dashed var(--line);
               aspect-ratio:9/19; display:grid; place-content:center; }
  .miss .shot b{ font-family:var(--mono); font-size:11px; letter-spacing:.12em;
                 color:var(--warn); }
  .wide{ grid-column:span 2; }
  .wide .shot{ background:none; box-shadow:none; padding:0; }
  .wide .shot img{ border:2px solid var(--line); border-radius:10px; }
  .key .shot{ box-shadow:0 0 0 3px var(--green), 0 5px 16px rgba(0,0,0,.13); }

  figcaption{ margin-top:10px; display:flex; flex-direction:column; gap:3px; }
  .no{ font-family:var(--mono); font-size:11px; font-weight:600; color:var(--ink-3);
       letter-spacing:.08em; font-variant-numeric:tabular-nums; }
  .keymark{ align-self:flex-start; font-size:11px; font-weight:700; color:#fff;
            background:var(--deep); border-radius:999px; padding:2px 9px; margin-bottom:1px; }
  .cap{ font-weight:700; font-size:14.5px; letter-spacing:-.015em; line-height:1.35; }
  .why{ color:var(--ink-2); font-size:12.8px; line-height:1.5; }
  .warn{ color:var(--warn); background:var(--warn-bg); font-size:11.5px; line-height:1.45;
         border-radius:7px; padding:5px 8px; margin-top:3px; }
  .chip{ align-self:flex-start; font-family:var(--mono); font-size:10px; letter-spacing:.05em;
         border:1.5px solid var(--line); border-radius:999px; padding:1px 8px;
         color:var(--ink-3); background:var(--card); }

  .notes{ margin-block:46px 0; }
  .notes h2{ font-size:13px; font-family:var(--mono); letter-spacing:.14em;
             text-transform:uppercase; color:var(--ink-3); font-weight:600; margin:0 0 14px; }
  .n{ background:var(--card); border:1px solid var(--line); border-left:5px solid var(--warn);
      border-radius:0 12px 12px 0; padding:15px 18px; margin-bottom:12px; }
  .n.ok{ border-left-color:var(--green); }
  .n b{ display:block; font-size:15px; margin-bottom:4px; }
  .n p{ margin:0; color:var(--ink-2); max-width:76ch; }

  footer{ margin-top:46px; padding-block:24px 60px; border-top:3px solid var(--deep);
          color:var(--ink-2); font-size:13px; }
  footer p{ margin:0 0 7px; max-width:76ch; }

  @media (max-width:420px){ .wide{ grid-column:span 1; } }
  @media (prefers-reduced-motion:reduce){ *{ animation:none!important; transition:none!important; } }
</style>'''

if __name__ == '__main__':
    build(inline='--inline' in sys.argv)
