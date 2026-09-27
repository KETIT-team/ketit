#!/usr/bin/env python3
"""장표에 클릭 단계를 넣는다.

무엇을 넣느냐가 아니라 **언제 넣느냐**가 요점이다. 모든 효과는 onClick이다 -
자동 재생이면 발표자가 말하는 순간에 못 맞추고, 그러면 시선 유도가 아니라 장식이 된다.

STEPS의 한 줄 = 클릭 한 번. 한 줄 안의 이름들은 같이 나온다.
이름은 gen.js가 objectName으로 붙인 것이다. 없는 이름은 오류로 세운다 -
조용히 넘기면 장표만 그대로이고 아무도 모른다.
"""
import re, sys, zipfile
from pathlib import Path

# 슬라이드 번호(1-based) -> [(효과, [도형 이름...]), ...]  한 항목이 클릭 한 번
# 표지가 두 장(정지 PNG + 찢기 GIF)이라 본문 장 번호는 「장표 아래 번호 + 1」이다.
STEPS = {
    # 지금은 비어 있다. 08장에 3단계를 넣었다가 2026-09-27에 뺐다 -
    # 그림 하나에 한 줄인 장이라 애니메이션이 할 일이 작고, 이 환경에서는
    # 재생을 확인할 방법이 없다(PowerPoint 없음, LibreOffice는 미리보기 안 함).
    #
    # 순서 자체가 요점인 장(12 더치 계단 등)이 나오면 여기에 적는다. 예:
    #   13: [('wipeL', ['x1-a']), ('wipeD', ['x2-b', 'x2-c'])],
    # 장 번호는 「장표 아래 번호 + 1」이다 - 표지가 두 장이라서.
}

# 장이 뜨자마자 저절로 도는 효과. 장 번호가 아니라 도형 이름으로 장을 찾는다 -
# 장을 넣고 빼도 번호를 따라 고칠 일이 없다. 이름은 gen.js가 objectName으로 붙인다.
#   (종류, [도형 이름...], 시작 ms, 길이 ms)
#   spin    계속 돈다(끝없이)
#   spin1   한 바퀴 돌고 멈춘다               (새로고침 - 세 번 부른다)
#   bob     아래로 갔다 돌아오기를 끝없이
#   nudge   아래로 한 번 툭 갔다 돌아온다     (가격 인하 화살표)
#   down    위에서 아래로 닦으며 나타난다     (계단의 세로 칸)
#   right   왼쪽에서 오른쪽으로 닦으며 나타난다 (계단의 가로 칸)
#   fade    서서히 나타난다                   (챗봇 칩)
# 효과를 확인할 PowerPoint가 이 환경에 없다 - 고치면 PowerPoint 슬라이드 쇼로 한 번 본다.
# 장마다 (시작, [효과...]). 시작은 'auto'(장이 뜨자마자) 또는 'click'(다음을 한 번 눌러야 시작).
# click이어도 한 번 누르면 그 장의 효과가 전부 시간표대로 돈다 - 칩마다 누르지 않는다.
AUTO = [
    # 10 손을 뗄 수가 없다 - 눌러야 돌기 시작한다(2026-09-27)
    # 누를 때마다 하나씩.
    # 첫 번째 - 새로고침이 한 바퀴씩 끊어서 세 번 돈다. 계속 돌리면 「로딩 중」으로 읽힌다 -
    #   이 장이 말하는 건 구매자가 몇 번이고 다시 누르는 것이다.
    ('click', [('spin1', ['tb-refresh'], t, 500) for t in (0, 900, 1800)]),
    # 두 번째 - 값이 한 칸씩 깎이고, 깎일 때마다 화살표가 한 번 툭 내려간다.
    ('click', [('nudge', ['tb-arrow'], 0, 220), ('fade', ['tb-a1', 'tb-p1'], 120, 250),
               ('nudge', ['tb-arrow'], 1000, 220), ('fade', ['tb-a2', 'tb-p2'], 1120, 250)]),
    # 09 버리거나, 팔거나 - 누르면 공연일에 절벽이 떨어지고 0원이 뜬다
    ('click', [('fade', ['cl-pill', 'cl-pill-t'], 0, 250), ('down', ['cl-line'], 150, 400),
               ('fade', ['cl-dot', 'cl-zero'], 550, 250)]),
    # 13 가격은 시간이 내린다 - 장이 뜨면 계단이 최저가까지 빠르게 내려온다(세로 → 가로, 칸마다 0.42초)
    ('auto', [(k, [f'dz-{k[0]}{i}'] + ([f'dz-c{i}', f'dz-l{i}'] if k == 'down' and i < 3 else []),
      300 + i * 420 + (0 if k == 'down' else 180), 200)
     for i in range(4) for k in ('down', 'right')]
    + [('fade', ['dz-floor', 'dz-dot'], 300 + 4 * 420, 250)]),
    # 13 - 이어서 한 번 누르면 구매자 상한이 들어와 세 번째 하락에서 자동결제된다. 팔린 뒤 칸은 흐려진다
    ('click', [('fade', ['ap-line', 'ap-label'], 0, 300),
               ('fade', ['ap-f0', 'ap-f1', 'ap-f2', 'ap-f3', 'ap-meet', 'ap-meet-t'], 450, 300),
               ('fade', ['ap-kick'], 900, 300)]),
    # 16 · 17 · 18 문제 해결 - 제목과 처음 화면이 문제, 한 번 누르면 해결이 뜬다
    ('click', [('fade', ['mo-2g', 'mo-2gt'], 0, 250), ('fade', ['mo-arc', 'mo-arct'], 250, 350),
               ('fade', ['mo-end', 'mo-endt', 'mo-endl'], 600, 300),
               ('fade', ['mo-r0i', 'mo-r0t', 'mo-r1i', 'mo-r1t'], 1000, 300)]),
    ('click', [('fade', ['es-b', 'es-i', 'es-t', 'es-s'], 0, 350),
               ('fade', ['es-db', 'es-di', 'es-dt'], 600, 300)]),
    ('click', [('fade', ['rg-a1', 'rg-b', 'rg-i', 'rg-t', 'rg-cb', 'rg-ct', 'rg-s'], 0, 350),
               ('fade', ['rg-a2', 'rg-rb', 'rg-rt'], 600, 300),
               ('fade', ['rg-ni', 'rg-nt'], 1000, 300)]),
    # 14 말로 찾는다 - 한 번 누르면 칩이 하나씩 뜬다(2026-09-27)
    ('click', [('fade', ['ch-arrow'], 0, 250)]
              + [('fade', [f'ch-{i}-b', f'ch-{i}-i', f'ch-{i}-t'], 200 + i * 450, 350) for i in range(3)]),
]

# presetID 22 = Wipe. subtype 4 = 아래로, 8 = 왼쪽에서.
FX = {'wipeL': ('22', '8', '600'), 'wipeD': ('22', '4', '500')}


def ids_by_name(xml):
    return {m.group(2): m.group(1)
            for m in re.finditer(r'<p:cNvPr id="(\d+)" name="([^"]+)"', xml)}


def build_timing(xml, steps):
    names = ids_by_name(xml)
    click_nodes = []
    for preset, group in steps:
        pid, sub, dur = FX[preset]
        behaviors = []
        for i, nm in enumerate(group):
            if nm not in names:
                raise SystemExit(f'도형 이름을 못 찾았다: {nm}')
            sid = names[nm]
            # 첫 도형만 클릭을 기다리고 나머지는 함께 나온다 = 클릭 한 번에 한 덩어리
            cond = ('<p:cond delay="0"/>' if i else '<p:cond delay="indefinite"/>')
            behaviors.append(
                f'<p:par><p:cTn id="0" fill="hold" nodeType="{"withEffect" if i else "clickEffect"}">'
                f'<p:stCondLst>{cond}</p:stCondLst><p:childTnLst>'
                f'<p:set><p:cBhvr><p:cTn id="0" dur="1" fill="hold"><p:stCondLst>'
                f'<p:cond delay="0"/></p:stCondLst></p:cTn><p:tgtEl><p:spTgt spid="{sid}"/></p:tgtEl>'
                f'<p:attrNameLst><p:attrName>style.visibility</p:attrName></p:attrNameLst>'
                f'</p:cBhvr><p:to><p:strVal val="visible"/></p:to></p:set>'
                f'<p:animEffect transition="in" filter="wipe(up)">'
                f'<p:cBhvr><p:cTn id="0" dur="{dur}"/>'
                f'<p:tgtEl><p:spTgt spid="{sid}"/></p:tgtEl></p:cBhvr></p:animEffect>'
                f'</p:childTnLst></p:cTn></p:par>')
        click_nodes.append(
            '<p:par><p:cTn id="0" fill="hold"><p:stCondLst><p:cond delay="indefinite"/>'
            '</p:stCondLst><p:childTnLst><p:par><p:cTn id="0" fill="hold">'
            '<p:stCondLst><p:cond delay="0"/></p:stCondLst><p:childTnLst>'
            + ''.join(behaviors) +
            '</p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par>')

    timing = (
        '<p:timing><p:tnLst><p:par><p:cTn id="1" dur="indefinite" restart="never" nodeType="tmRoot">'
        '<p:childTnLst><p:seq concurrent="1" nextAc="seek"><p:cTn id="2" dur="indefinite" '
        'nodeType="mainSeq"><p:childTnLst>' + ''.join(click_nodes) +
        '</p:childTnLst></p:cTn><p:prevCondLst><p:cond evt="onPrev" delay="0">'
        '<p:tgtEl><p:sldTgt/></p:tgtEl></p:cond></p:prevCondLst>'
        '<p:nextCondLst><p:cond evt="onNext" delay="0">'
        '<p:tgtEl><p:sldTgt/></p:tgtEl></p:cond></p:nextCondLst></p:seq>'
        '</p:childTnLst></p:cTn></p:par></p:tnLst></p:timing>')

    # id는 문서 안에서 유일해야 한다. 자리표시자 0을 2부터 차례로 채운다.
    n = [2]
    def nxt(_):
        n[0] += 1
        return f'<p:cTn id="{n[0]}"'
    return re.sub(r'<p:cTn id="0"', nxt, timing)


def auto_node(kind, sid, delay, dur, ntype='withEffect'):
    tgt = f'<p:tgtEl><p:spTgt spid="{sid}"/></p:tgtEl>'
    if kind == 'spin':
        return (f'<p:par><p:cTn id="0" presetID="8" presetClass="emph" presetSubtype="0" '
                f'repeatCount="indefinite" fill="hold" nodeType="{ntype}"><p:stCondLst>'
                f'<p:cond delay="{delay}"/></p:stCondLst><p:childTnLst><p:animRot by="21600000">'
                f'<p:cBhvr><p:cTn id="0" dur="{dur}" fill="hold"/>{tgt}<p:attrNameLst>'
                f'<p:attrName>r</p:attrName></p:attrNameLst></p:cBhvr></p:animRot>'
                f'</p:childTnLst></p:cTn></p:par>')
    if kind == 'spin1':
        return (f'<p:par><p:cTn id="0" presetID="8" presetClass="emph" presetSubtype="0" '
                f'accel="30000" decel="30000" fill="hold" nodeType="{ntype}"><p:stCondLst>'
                f'<p:cond delay="{delay}"/></p:stCondLst><p:childTnLst><p:animRot by="21600000">'
                f'<p:cBhvr><p:cTn id="0" dur="{dur}" fill="hold"/>{tgt}<p:attrNameLst>'
                f'<p:attrName>r</p:attrName></p:attrNameLst></p:cBhvr></p:animRot>'
                f'</p:childTnLst></p:cTn></p:par>')
    if kind == 'nudge':
        return (f'<p:par><p:cTn id="0" presetID="0" presetClass="path" presetSubtype="0" '
                f'decel="100000" fill="hold" nodeType="{ntype}"><p:stCondLst>'
                f'<p:cond delay="{delay}"/></p:stCondLst><p:childTnLst>'
                f'<p:animMotion origin="layout" path="M 0 0 L 0 0.02 E" pathEditMode="relative" '
                f'ptsTypes="AA"><p:cBhvr><p:cTn id="0" dur="{dur}" autoRev="1" fill="hold"/>{tgt}'
                f'<p:attrNameLst><p:attrName>ppt_x</p:attrName><p:attrName>ppt_y</p:attrName>'
                f'</p:attrNameLst></p:cBhvr><p:rCtr x="0" y="0"/></p:animMotion>'
                f'</p:childTnLst></p:cTn></p:par>')
    if kind == 'bob':
        return (f'<p:par><p:cTn id="0" presetID="0" presetClass="path" presetSubtype="0" '
                f'repeatCount="indefinite" fill="hold" nodeType="{ntype}"><p:stCondLst>'
                f'<p:cond delay="{delay}"/></p:stCondLst><p:childTnLst>'
                f'<p:animMotion origin="layout" path="M 0 0 L 0 0.025 E" pathEditMode="relative" '
                f'ptsTypes="AA"><p:cBhvr><p:cTn id="0" dur="{dur}" autoRev="1" fill="hold"/>{tgt}'
                f'<p:attrNameLst><p:attrName>ppt_x</p:attrName><p:attrName>ppt_y</p:attrName>'
                f'</p:attrNameLst></p:cBhvr><p:rCtr x="0" y="0"/></p:animMotion>'
                f'</p:childTnLst></p:cTn></p:par>')
    # wipe(방향)의 방향은 닦기가 시작되는 가장자리다 - 위에서 아래로는 wipe(up), 왼쪽에서 오른쪽으로는
    # wipe(left). 진행 방향으로 넣었더니 계단이 거꾸로(아래→위, 오른쪽→왼쪽) 그려졌다(2026-09-27).
    if kind == 'fadeout':
        return (f'<p:par><p:cTn id="0" presetID="10" presetClass="exit" presetSubtype="0" '
                f'fill="hold" grpId="1" nodeType="{ntype}"><p:stCondLst><p:cond delay="{delay}"/>'
                f'</p:stCondLst><p:childTnLst><p:animEffect transition="out" filter="fade">'
                f'<p:cBhvr><p:cTn id="0" dur="{dur}"/>{tgt}</p:cBhvr></p:animEffect>'
                f'<p:set><p:cBhvr><p:cTn id="0" dur="1" fill="hold"><p:stCondLst>'
                f'<p:cond delay="{dur - 1}"/></p:stCondLst></p:cTn>{tgt}<p:attrNameLst>'
                f'<p:attrName>style.visibility</p:attrName></p:attrNameLst></p:cBhvr><p:to>'
                f'<p:strVal val="hidden"/></p:to></p:set></p:childTnLst></p:cTn></p:par>')
    pid, sub, flt = {'down': ('22', '1', 'wipe(up)'), 'right': ('22', '8', 'wipe(left)'),
                     'fade': ('10', '0', 'fade')}[kind]
    return (f'<p:par><p:cTn id="0" presetID="{pid}" presetClass="entr" presetSubtype="{sub}" '
            f'fill="hold" grpId="0" nodeType="{ntype}"><p:stCondLst><p:cond delay="{delay}"/>'
            f'</p:stCondLst><p:childTnLst><p:set><p:cBhvr><p:cTn id="0" dur="1" fill="hold">'
            f'<p:stCondLst><p:cond delay="0"/></p:stCondLst></p:cTn>{tgt}<p:attrNameLst>'
            f'<p:attrName>style.visibility</p:attrName></p:attrNameLst></p:cBhvr><p:to>'
            f'<p:strVal val="visible"/></p:to></p:set><p:animEffect transition="in" filter="{flt}">'
            f'<p:cBhvr><p:cTn id="0" dur="{dur}"/>{tgt}</p:cBhvr></p:animEffect>'
            f'</p:childTnLst></p:cTn></p:par>')


def build_auto(xml, groups):
    """groups = [(start, effects), ...]. 묶음마다 mainSeq의 한 단계가 된다 - 'auto'는 장이 뜨자마자
    (첫 묶음일 때) 또는 앞 묶음이 끝난 뒤, 'click'은 다음을 한 번 눌렀을 때 시작한다."""
    names = ids_by_name(xml)
    sp_ids = set(re.findall(r'<p:nvSpPr><p:cNvPr id="(\d+)"', xml))
    steps, bld = [], []
    for gi, (start, effects) in enumerate(groups):
        nodes = []
        for kind, group, delay, dur in effects:
            for nm in group:
                if nm not in names:
                    raise SystemExit(f'도형 이름을 못 찾았다: {nm}')
                sid = names[nm]
                ntype = 'clickEffect' if start == 'click' and not nodes else 'withEffect'
                nodes.append(auto_node(kind, sid, delay, dur, ntype))
                if kind in ('down', 'right', 'fade', 'fadeout') and sid in sp_ids:
                    b = f'<p:bldP spid="{sid}" grpId="{1 if kind == "fadeout" else 0}" animBg="1"/>'
                    if b not in bld:
                        bld.append(b)
        cond = '<p:cond delay="indefinite"/>'
        if start == 'auto' and gi == 0:
            cond += '<p:cond evt="onBegin" delay="0"><p:tn val="2"/></p:cond>'
        steps.append('<p:par><p:cTn id="0" fill="hold"><p:stCondLst>' + cond +
                     '</p:stCondLst><p:childTnLst><p:par><p:cTn id="0" fill="hold"><p:stCondLst>'
                     '<p:cond delay="0"/></p:stCondLst><p:childTnLst>' + ''.join(nodes) +
                     '</p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par>')
    timing = (
        '<p:timing><p:tnLst><p:par><p:cTn id="1" dur="indefinite" restart="never" nodeType="tmRoot">'
        '<p:childTnLst><p:seq concurrent="1" nextAc="seek"><p:cTn id="2" dur="indefinite" '
        'nodeType="mainSeq"><p:childTnLst>' + ''.join(steps) +
        '</p:childTnLst></p:cTn><p:prevCondLst><p:cond evt="onPrev" delay="0">'
        '<p:tgtEl><p:sldTgt/></p:tgtEl></p:cond></p:prevCondLst>'
        '<p:nextCondLst><p:cond evt="onNext" delay="0">'
        '<p:tgtEl><p:sldTgt/></p:tgtEl></p:cond></p:nextCondLst></p:seq>'
        '</p:childTnLst></p:cTn></p:par></p:tnLst>'
        + (f'<p:bldLst>{"".join(bld)}</p:bldLst>' if bld else '') + '</p:timing>')
    n = [2]
    def nxt(_):
        n[0] += 1
        return f'<p:cTn id="{n[0]}"'
    return re.sub(r'<p:cTn id="0"', nxt, timing)

def main(src, dst):
    zin = zipfile.ZipFile(src)
    items = {i.filename: zin.read(i.filename) for i in zin.infolist()}
    zin.close()
    for num, steps in STEPS.items():
        key = f'ppt/slides/slide{num}.xml'
        xml = items[key].decode('utf-8')
        if '<p:timing>' in xml:
            xml = re.sub(r'<p:timing>.*?</p:timing>', '', xml, flags=re.S)
        xml = xml.replace('</p:sld>', build_timing(xml, steps) + '</p:sld>')
        items[key] = xml.encode('utf-8')
        print(f'slide{num}: 클릭 {len(steps)}단계')
    slides = [k for k in items if re.fullmatch(r'ppt/slides/slide\d+\.xml', k)]
    per = {}
    for start, effects in AUTO:
        first = effects[0][1][0]
        hit = [k for k in slides if f'name="{first}"' in items[k].decode('utf-8')]
        if len(hit) != 1:
            raise SystemExit(f'{first}가 든 장이 {len(hit)}개다')
        per.setdefault(hit[0], []).append((start, effects))
    for key, groups in per.items():
        xml = items[key].decode('utf-8')
        if '<p:timing>' in xml:
            raise SystemExit(f'{key}에 이미 애니메이션이 있다 - STEPS와 AUTO를 한 장에 같이 쓰지 않는다')
        items[key] = xml.replace('</p:sld>', build_auto(xml, groups) + '</p:sld>').encode('utf-8')
        print(f'{key}: ' + ' → '.join(f'{st} {len(ef)}' for st, ef in groups))
    with zipfile.ZipFile(dst, 'w', zipfile.ZIP_DEFLATED) as z:
        for name, data in items.items():
            z.writestr(name, data)
    print('WROTE', dst)


if __name__ == '__main__':
    a = sys.argv[1:] or ['../KETIT-최종발표.pptx', '../KETIT-최종발표.pptx']
    main(Path(a[0]), Path(a[1]))
