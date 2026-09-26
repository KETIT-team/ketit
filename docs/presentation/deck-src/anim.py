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
    with zipfile.ZipFile(dst, 'w', zipfile.ZIP_DEFLATED) as z:
        for name, data in items.items():
            z.writestr(name, data)
    print('WROTE', dst)


if __name__ == '__main__':
    a = sys.argv[1:] or ['../KETIT-최종발표.pptx', '../KETIT-최종발표.pptx']
    main(Path(a[0]), Path(a[1]))
