#!/usr/bin/env python3
"""Build 부산_겨울여행_수첩.html as one self-contained file."""
import re, base64, html, io, os, sys, urllib.request
from urllib.parse import quote
from fontTools import subset
from fontTools.ttLib import TTFont

HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.path.join(HERE, "assets")
CACHE = os.path.join(HERE, ".cache")
OUT = sys.argv[1] if len(sys.argv) > 1 else os.path.join(HERE, "..", "부산_겨울여행_수첩.html")
FONTS = {  # SIL OFL 1.1, google/fonts
    "pen.ttf": "https://raw.githubusercontent.com/google/fonts/main/ofl/nanumpenscript/NanumPenScript-Regular.ttf",
    "gothic.ttf": "https://raw.githubusercontent.com/google/fonts/main/ofl/nanumgothic/NanumGothic-Regular.ttf",
    "gothicb.ttf": "https://raw.githubusercontent.com/google/fonts/main/ofl/nanumgothic/NanumGothic-Bold.ttf",
}

def font(name):
    os.makedirs(CACHE, exist_ok=True)
    path = os.path.join(CACHE, name)
    if not os.path.exists(path):
        urllib.request.urlretrieve(FONTS[name], path)
    return path

def esc(s):
    return html.escape(s, quote=True)

def naver(q):
    return "https://map.naver.com/p/search/" + quote(q)

# status: ok = 확인됨, sub = 2차 출처, no = 미확인
BADGE = {"ok": "확인됨", "sub": "2차 출처", "no": "미확인", "plan": "희망 시각"}

DAY1 = {
    "id": "d1",
    "date": "12월 12일 토요일",
    "title": "전포 골목에서 광안리 밤바다까지",
    "items": [
        dict(pin=1, t="15:00", name="부산역 도착",
             desc="도시철도 1호선(노포 방면)을 타고 서면역까지 가요. 서면역에서 전포 카페거리 쪽으로 천천히 걸어가면 돼요.",
             addr="부산 동구 중앙대로 206 (부산역)", q="부산역", xy=(78, 412)),
        dict(pin=2, t="15:40–16:30", name="피클스 전포본점",
             desc="늦은 점심으로 잠봉뵈르 피자를 하나 시켜 나눠 먹어요. 마지막 주문은 20:00이라 여유 있어요.",
             addr="부산 부산진구 서전로46번길 62-14, 1층",
             info="11:00–21:00 · 라스트오더 20:00 · 잠봉뵈르 피자 25,000원(블로그 기준)",
             badge="sub", note="주소·영업시간은 블로그 후기 기준이고, ‘전포본점’ 지점 표기는 확인하지 못했어요.",
             q="피클스 전포", xy=(272, 198)),
        dict(pin=3, t="16:30–17:40", name="전포 옷 구경",
             desc="피클스와 같은 골목의 스즈코부터 시작해서 묘미빈티지, 골목 곳곳의 옷가게와 편집숍을 천천히 둘러봐요. 서로 어울리는 옷을 골라 주기로 해요.",
             addr="스즈코: 서전로46번길 62-4, 2층 · 묘미빈티지: 서전로38번길 43-3, 2층",
             info="스즈코 13:00–20:00 · 묘미빈티지 영업시간 미확인 · 전포 골목 가게는 대부분 저녁 8~9시쯤 닫아요",
             badge="sub", q="스즈코 전포", q2=("묘미빈티지", "묘미빈티지 전포"), xy=(250, 226)),
        dict(pin=4, t="17:40–18:40", name="바이닐하우스 전포",
             desc="쇼핑백은 잠깐 내려 두고, 커피를 마시며 서로에게 들려주고 싶은 LP를 한 장씩 골라 와요.",
             addr="부산 부산진구 전포대로210번길 21, 2층",
             info="매일 12:00–24:00 · 전포역 7·8번 출구 근처",
             badge="sub", q="바이닐하우스 전포", xy=(318, 186)),
        dict(pin=5, t="18:50–19:30", name="부엉이 캐리커쳐 서면 본점",
             desc="둘이 함께 앉아 커플 캐리커쳐를 한 장 그려 받아요. 여행 첫날 기념으로 숙소에 가져가요.",
             addr="부산 부산진구 중앙대로680번가길 38, 1층 (서면역 2번 출구에서 걸어서 5분)",
             info="토 13:00–23:00 · 0507-1488-3200",
             badge="sub", note="주말 저녁엔 기다릴 수 있어요. 가기 전에 전화로 대기 시간과 커플 가격을 물어봐요.",
             q="부엉이 캐리커쳐 서면", xy=(196, 186)),
        dict(pin=None, t="19:30–20:45", name="광안리로 이동 · 숙소 체크인",
             desc="바로 앞 서면역에서 2호선을 타고 광안역까지 가요(약 20분). 택시도 20~25분이에요. 숙소는 광안리 메인 해변로에 있어서 짐만 풀고 바로 백사장으로 나가면 돼요.",
             addr="숙소 후보 ① 호메르스호텔 · 광안해변로 217 / ② 켄트호텔 광안리 by 켄싱턴 · 광안해변로 229",
             info="두 곳 모두 해수욕장 바로 앞, 걸어서 1~2분 · 광안대교 쪽 오션뷰 객실로 예약 · 켄트호텔 체크인 15:00 · 체크아웃 11:00(예약 사이트 기준)",
             badge="no", note="아직 예약 전이에요. 오션뷰(바다 쪽) 객실인지 꼭 확인하고 예약해요.",
             links=[("네이버지도 · 호메르스호텔", "https://map.naver.com/p/search/%ED%98%B8%EB%A9%94%EB%A5%B4%EC%8A%A4%ED%98%B8%ED%85%94"),
                    ("네이버지도 · 켄트호텔 광안리", "https://map.naver.com/p/search/%EC%BC%84%ED%8A%B8%ED%98%B8%ED%85%94%20%EA%B4%91%EC%95%88%EB%A6%AC")],
             move=True),
        dict(pin=6, t="20:45", name="광안리해수욕장 도착",
             desc="광안대교 불빛이 잘 보이는 백사장 가운데쯤에 자리를 잡아요. 겨울 바닷바람이 세니 목도리 꼭 챙겨요.",
             addr="부산 수영구 광안해변로 219 일대", q="광안리해수욕장", xy=(530, 232)),
        dict(pin=7, t="21:00–21:15", name="광안리 M 드론라이트쇼",
             desc="12월 12일 공지된 주제는 「얼음왕국: 사라진 태양」이에요. 동절기 토요일은 19:00와 21:00 두 번 열리고, 한 번에 12분쯤 해요.",
             info="동절기(10~2월) 토요일 19:00 · 21:00 · 약 12분 · 둘째 주라 레이저 없는 드론 단독 공연 예상",
             badge="sub", note="비·강풍 등 당일 기상에 따라 지연되거나 취소될 수 있어요. 주제명은 공지 페이지를 직접 열어 확인하지 못했어요.",
             links=[("12월 공연 프로그램", "https://www.visitbusan.net/schedule/view.do?boardId=BBS_0000009&dataSid=6521&menuCd=DOM_000000204012000000"),
                    ("공식 공연 시간", "https://www.gwangallimdrone.co.kr/overview")],
             q="광안리해수욕장", xy=(566, 270)),
        dict(pin=8, t="21:20–22:30", name="해피몽크",
             desc="늦은 저녁과 맥주로 하루를 정리해요. 들어가자마자 주방 주문 마감 시간을 먼저 물어봐요.",
             addr="부산 수영구 광안해변로 187",
             info="토 12:00–04:00(트립어드바이저 기준) · 주방 마감 미확인",
             badge="sub", q="해피몽크 광안리", xy=(488, 254)),
        dict(pin=None, t="22:30 이후", name="선택: 칵테일 한 잔 또는 숙소로",
             desc="아직 힘이 남으면 광안리 바 거리에서 한 잔 더, 피곤하면 내일을 위해 숙소로 돌아가요.", free=True),
    ],
}

DAY2 = {
    "id": "d2",
    "date": "12월 13일 일요일",
    "title": "광안리와 해운대, 21:40 부산역 KTX",
    "items": [
        dict(pin=1, t="10:30–11:00", name="숙소 체크아웃",
             desc="오늘은 해운대에서 부산역으로 바로 가니까 짐을 전부 챙겨 나와요. 캐리어가 크면 부산역 물품보관함을 생각해 둬요.",
             addr="광안해변로 217(호메르스) 또는 229(켄트) — 예약한 곳 기준",
             info="두 후보 모두 브런치 장소(광안해변로 235)까지 걸어서 2~3분", badge="no", q="광안리해수욕장", xy=(112, 244)),
        dict(pin=2, t="11:00–12:00", name="워킹홀리데이 광안",
             desc="바다가 보이는 창가 자리에서 브런치를 먹어요. 광안해변로 235의 광안점이에요.",
             addr="부산 수영구 광안해변로 235, 3층",
             info="09:00–22:30 · 라스트오더 21:30(다이닝코드 기준)",
             badge="sub", note="출처마다 브런치 시간이 달라요. 전날 전화나 네이버로 한 번 확인해요.",
             q="워킹홀리데이 광안점", xy=(150, 270)),
        dict(pin=3, t="12:00–12:50", name="광안리해수욕장 → 민락항 산책",
             desc="백사장을 따라 민락항 쪽으로 걸어요. 낮에 보는 광안대교는 또 다른 느낌이에요.",
             addr="부산 수영구 광안해변로 219 일대", q="민락항", xy=(222, 298)),
        dict(pin=4, t="12:50–13:40", name="밀락더마켓",
             desc="소품 가게를 구경하고, 바다 쪽 계단 좌석에 나란히 앉아 잠깐 쉬어 가요.",
             addr="부산 수영구 민락수변로17번길 56",
             info="매일 10:00–24:00(대부분의 출처 기준) · 매장별 시간은 다름",
             badge="sub", q="밀락더마켓", xy=(286, 272)),
        dict(pin=None, t="13:40–14:20", name="해리단길로 이동",
             desc="택시를 기준으로 잡은 시간이에요. 일요일 오후 해운대 쪽은 막힐 수 있어 여유를 두었어요.", move=True),
        dict(pin=5, t="14:20–15:50", name="해리단길",
             desc="옛 해운대역 뒤편 골목에 모인 소품숍과 카페를 천천히 둘러봐요. 시간이 넉넉하니 마음에 드는 카페에서 쉬어 가도 좋아요.",
             addr="부산 해운대구 우동 해리단길 일대", q="해리단길", xy=(500, 102)),
        dict(pin=6, t="16:00–17:30", name="해운대해수욕장 · 동백섬 노을 산책",
             desc="백사장을 따라 동백섬 쪽으로 걸으며 해 지는 바다를 봐요. 12월 중순 부산 일몰은 17시 15분 무렵이에요.",
             addr="부산 해운대구 해운대해변로 264 일대", q="해운대해수욕장", xy=(560, 232)),
        dict(pin=7, t="17:30–19:00", name="구남로 · 해운대전통시장 저녁",
             desc="시장 골목에서 따뜻한 국물 요리나 분식으로 여유 있게 저녁을 먹어요.",
             addr="부산 해운대구 구남로41번길 일대", q="해운대전통시장", xy=(592, 172)),
        dict(pin=None, t="19:00–19:50", name="해운대 밤바다 · 카페에서 마무리",
             desc="불 켜진 해운대 바다를 한 번 더 보고, 따뜻한 음료로 여행을 정리해요. 19:50에는 해운대역으로 가요.", free=True),
        dict(pin=8, t="19:50–21:10", name="해운대역 → 서면 환승 → 부산역",
             desc="2호선 해운대역에서 서면역까지 가서 1호선으로 갈아타고 부산역으로 가요. 걷고 기다리는 시간까지 80분을 잡았어요.",
             info="2호선 → 서면역 1호선 환승 → 부산역", q="해운대역", xy=(540, 140)),
        dict(pin=9, t="21:10 도착 · 21:40 출발", name="부산 → 광명 KTX",
             desc="출발 30분 전인 21:10까지 부산역에 도착해요. 짐을 맡겼다면 찾아서 여유 있게 승강장으로 가요.",
             ktx=True, links=[("코레일 승차권 조회", "https://www.korail.com/ticket/search/general")],
             q="부산역", xy=(46, 440)),
    ],
}

KTX_HTML = """
<ul class="ktx">
  <li><b>부산역 도착</b> 21:10 · <b>출발</b> 21:40</li>
  <li><span class="b no">미확인</span> 광명 도착 시각은 승차권에서 확인해요. 이 시간대 열차는 자정 무렵 도착하는 경우가 많아요.</li>
</ul>
"""

def day_map(day, bg):
    pins = [it for it in day["items"] if it.get("pin")]
    pts = " ".join(f"{it['xy'][0]},{it['xy'][1]}" for it in pins)
    g = []
    for it in pins:
        x, y = it["xy"]
        g.append(
            f'<g class="pin" data-pin="{it["pin"]}" tabindex="0" role="button" aria-label="{it["pin"]}번 {esc(it["name"])} 일정으로 이동" transform="translate({x} {y})">'
            f'<circle class="hit" r="24"/><circle class="halo" r="19"/><circle class="dot" r="13"/>'
            f'<text class="num" y="5">{it["pin"]}</text></g>')
    return f'''
<svg class="map" viewBox="0 0 640 480" data-day="{day["id"]}" aria-label="{esc(day["date"])} 손그림 동선 지도">
  <defs><filter id="rough-{day["id"]}"><feTurbulence baseFrequency="0.035" numOctaves="2" seed="4"/><feDisplacementMap in="SourceGraphic" scale="3"/></filter></defs>
  <g class="bg" filter="url(#rough-{day["id"]})">{re.sub(r"<text.*?</text>", "", bg)}</g>
  <g class="labels">{"".join(re.findall(r"<text.*?</text>", bg))}</g>
  <polyline class="route" points="{pts}"/>
  {"".join(g)}
</svg>'''

BG1 = '''
<path class="sea" d="M330 480 C350 430 380 380 420 330 C450 295 475 285 505 288 C540 292 575 296 605 278 C620 270 632 262 640 256 L640 480 Z"/>
<path class="coast" d="M330 480 C350 430 380 380 420 330 C450 295 475 285 505 288 C540 292 575 296 605 278 C620 270 632 262 640 256"/>
<path class="sand" d="M470 292 C500 282 540 290 600 276" />
<path class="bridge" d="M425 360 C500 335 570 322 640 316"/>
<text class="lbl small" x="520" y="352">광안대교</text>
<path class="rail" d="M78 412 C120 360 170 260 222 168"/>
<text class="lbl small" x="112" y="318" transform="rotate(-58 112 318)">1호선</text>
<path class="rail" d="M222 168 C300 150 400 175 505 215"/>
<text class="lbl small" x="380" y="160">2호선 · 택시</text>
<rect class="station" x="214" y="160" width="16" height="16" rx="3"/>
<text class="lbl" x="140" y="150">서면역</text>
<ellipse class="zone" cx="285" cy="186" rx="68" ry="62"/>
<text class="lbl big" x="196" y="104">전포 카페거리</text>
<text class="lbl big" x="470" y="196">광안리</text>
<text class="lbl small" x="30" y="456">부산역</text>
<text class="lbl small sea-lbl" x="540" y="430">바다</text>
'''

BG2 = '''
<path class="sea" d="M0 330 C60 300 110 290 160 290 C200 292 240 304 300 300 L330 298 L338 300 C370 305 410 312 440 302 C470 290 490 250 520 244 C560 238 600 244 640 252 L640 480 L0 480 Z"/>
<path class="coast" d="M0 330 C60 300 110 290 160 290 C200 292 240 304 300 300 L330 298 M338 300 C370 305 410 312 440 302 C470 290 490 250 520 244 C560 238 600 244 640 252"/>
<path class="river" d="M334 300 C330 240 340 160 352 80 C356 50 360 20 362 0"/>
<text class="lbl small" x="378" y="250" transform="rotate(-84 378 250)">수영강</text>
<circle class="island" cx="452" cy="300" r="16"/>
<text class="lbl small" x="430" y="334">동백섬</text>
<path class="bridge" d="M0 420 C120 380 230 340 330 318"/>
<text class="lbl small" x="120" y="408">광안대교</text>
<path class="rail" d="M540 140 C430 120 300 200 200 330 C150 390 90 430 46 440"/>
<text class="lbl small" x="200" y="150">2호선 → 서면 → 1호선</text>
<text class="lbl big" x="76" y="216">광안리</text>
<text class="lbl big" x="250" y="246">민락</text>
<text class="lbl big" x="470" y="66">해운대</text>
<text class="lbl small" x="66" y="470">부산역 ↙ 지도 밖, 서남쪽</text>
<text class="lbl small sea-lbl" x="520" y="420">바다</text>
'''

def item_html(day, i, it):
    cls = ["item"]
    if it.get("move"): cls.append("move")
    if it.get("free"): cls.append("free")
    pin = it.get("pin")
    mark = f'<span class="pnum">{pin}</span>' if pin else ('<span class="pnum ghost">→</span>' if it.get("move") else '<span class="pnum ghost">＋</span>')
    idattr = f' id="{day["id"]}-p{pin}" data-pin="{pin}"' if pin else ""
    parts = [f'<li class="{" ".join(cls)}"{idattr}>', mark, '<div class="body">',
             f'<p class="time">{esc(it["t"])}</p>',
             f'<h3 class="pname">{esc(it["name"])}']
    if it.get("badge"):
        parts.append(f' <span class="b {it["badge"]}">{BADGE[it["badge"]]}</span>')
    parts.append('</h3>')
    parts.append(f'<p class="desc">{esc(it["desc"])}</p>')
    if it.get("ktx"):
        parts.append(KTX_HTML)
    if it.get("addr"):
        parts.append(f'<p class="addr"><span class="k">주소</span>{esc(it["addr"])}</p>')
    if it.get("info"):
        parts.append(f'<p class="addr"><span class="k">정보</span>{esc(it["info"])}</p>')
    if it.get("note"):
        parts.append(f'<p class="note">{esc(it["note"])}</p>')
    links = []
    if it.get("q"):
        links.append((f"네이버지도", naver(it["q"])))
    if it.get("q2"):
        links.append((f"네이버지도 · {it['q2'][0]}", naver(it["q2"][1])))
    links += it.get("links", [])
    if links:
        parts.append('<p class="links">' + "".join(
            f'<a href="{esc(u)}" target="_blank" rel="noopener">{esc(l)} ↗</a>' for l, u in links) + '</p>')
    parts.append('</div></li>')
    return "".join(parts)

def day_section(day, bg, photo=None):
    items = "".join(item_html(day, i, it) for i, it in enumerate(day["items"]))
    ph = ""
    if photo:
        ph = f'''<figure class="polaroid tilt-r"><span class="tape t1"></span><span class="tape t2"></span>
<img src="data:image/jpeg;base64,{photo}" alt="해운대해수욕장 백사장과 파라솔, 뒤로 보이는 해운대 빌딩 숲" width="1100" height="635">
<figcaption>해운대해수욕장 · 여름에 찍힌 사진이라 겨울엔 파라솔이 없어요 <small>사진: StephNurnberg, CC BY 2.0</small></figcaption></figure>'''
    num = "첫째 날" if day["id"] == "d1" else "둘째 날"
    return f'''
<section class="day" id="{day["id"]}">
  <header class="dayhead"><p class="daynum">{num}</p><h2>{esc(day["date"])}</h2><p class="daysub">{esc(day["title"])}</p></header>
  {ph}
  <div class="pair">
    <div class="mapcard">
      <span class="tape t3"></span>
      <div class="mapbar"><span class="maptitle">우리 동선</span>
        <span class="zoom"><button type="button" data-z="in" aria-label="지도 확대">＋</button><button type="button" data-z="out" aria-label="지도 축소">－</button><button type="button" data-z="reset" aria-label="지도 원래 크기">⟲</button></span></div>
      <div class="mapwrap">{day_map(day, bg)}
        <div class="compass" aria-hidden="true"><span>N</span>↑</div>
      </div>
      <p class="scale">손그림 약도 · 방향은 실제와 같고 <b>축척은 생략</b>했어요.</p>
    </div>
    <ol class="timeline">{items}</ol>
  </div>
</section>'''

def b64(path):
    return base64.b64encode(open(path, "rb").read()).decode()

g_photo = b64(os.path.join(ASSETS, "gwangalli.jpg"))
h_photo = b64(os.path.join(ASSETS, "haeundae.jpg"))

CHECK = '''
<section class="check" id="check">
  <h2 class="hand">여행 전에 꼭 확인할 것</h2>
  <ul class="todo">
    
    <li><button type="button" class="box" aria-pressed="false" aria-label="완료"></button><span><b>KTX</b> — 12월 13일 부산 21:40 출발 승차권과 광명 도착 시각 확인. 부산역에는 21:10까지. <a href="https://www.korail.com/ticket/search/general" target="_blank" rel="noopener">코레일 조회 ↗</a></span></li>
    <li><button type="button" class="box" aria-pressed="false" aria-label="완료"></button><span><b>광안리 숙소</b> — 해변 앞 광안해변로 오션뷰 객실로 예약. 후보: 호메르스호텔(광안해변로 217) · 켄트호텔 광안리 by 켄싱턴(광안해변로 229). 체크인 20시 전후 가능한지 확인.</span></li>
    <li><button type="button" class="box" aria-pressed="false" aria-label="완료"></button><span><b>드론쇼</b> — 12일 당일 공식 사이트에서 진행·취소 공지 확인. <a href="https://www.gwangallimdrone.co.kr/overview" target="_blank" rel="noopener">공식 공연 시간 ↗</a></span></li>
    <li><button type="button" class="box" aria-pressed="false" aria-label="완료"></button><span><b>해피몽크</b> 토요일 주방 마감, <b>워킹홀리데이 광안점</b> 일요일 브런치 시간 전화 확인.</span></li>
  </ul>
  <p class="legend"><span class="b ok">확인됨</span> 공식 출처로 확인 · <span class="b sub">2차 출처</span> 블로그·시간표 사이트·여행 플랫폼 기준 · <span class="b no">미확인</span> 날짜별 운행·예약·숙소처럼 아직 확인 못 한 것 <br><small>정보 정리: 2026년 12월 5일. 공식 사이트(드론쇼·코레일·네이버 예약)는 이 수첩을 만드는 환경에서 직접 열리지 않아 검색 결과와 2차 출처로 대조했어요.</small></p>
</section>'''

CREDITS = '''
<section class="credits" id="credits">
  <h2 class="hand">사진 · 글꼴 출처</h2>
  <ul>
    <li><b>표지 · 광안리 사진</b> “Gwangalli Beach in Busan” (2022-10-28) — 작가 Leeyj0401, <a href="https://creativecommons.org/licenses/by-sa/4.0" target="_blank" rel="noopener">CC BY-SA 4.0</a>, <a href="https://commons.wikimedia.org/wiki/File:Gwangalli_Beach_in_Busan.jpg" target="_blank" rel="noopener">원본 (Wikimedia Commons)</a>. 크기를 줄이고 압축했으며 같은 라이선스로 공유합니다.</li>
    <li><b>둘째 날 · 해운대 사진</b> “Haeundae Beach in Busan” (2013-08-18) — 작가 StephNurnberg (Flickr), <a href="https://creativecommons.org/licenses/by/2.0" target="_blank" rel="noopener">CC BY 2.0</a>, <a href="https://commons.wikimedia.org/wiki/File:Haeundae_Beach_in_Busan.jpg" target="_blank" rel="noopener">원본 (Wikimedia Commons)</a>. 크기를 줄이고 압축했습니다.</li>
    <li><b>가게 사진</b> 재사용이 허락된 실제 사진을 찾지 못해 가게는 주소와 네이버지도 링크로 안내했어요.</li>
    <li><b>글꼴</b> 나눔손글씨 펜, 나눔고딕 — NAVER, <a href="https://openfontlicense.org" target="_blank" rel="noopener">SIL Open Font License 1.1</a>. 이 수첩에 쓰인 글자만 담아 파일 안에 넣었어요.</li>
    <li><b>지도</b> 직접 그린 약도예요. 실제 거리·축척은 맞지 않으니 길 찾기는 네이버지도 링크를 써 주세요.</li>
  </ul>
</section>'''

body = f'''
<nav class="tabs" aria-label="날짜 바로가기">
  <a href="#cover">표지</a><a href="#d1">12.12 토</a><a href="#d2">12.13 일</a><a href="#check">확인할 것</a><a href="#credits">출처</a>
</nav>
<main class="paper">
<section class="cover" id="cover">
  <p class="kicker">둘이서 · 1박 2일</p>
  <h1>부산, 둘이 걷는 겨울</h1>
  <p class="dates">2026. 12. 12 토 — 12. 13 일</p>
  <figure class="polaroid tilt-l big"><span class="tape t1"></span><span class="tape t2"></span>
    <img src="data:image/jpeg;base64,{g_photo}" alt="흐린 날 바위 위 갈매기들 너머로 보이는 광안대교와 해변 빌딩" width="1100" height="825">
    <figcaption>광안리에서 본 광안대교 <small>사진: Leeyj0401, CC BY-SA 4.0</small></figcaption></figure>
  <div class="route-strip">
    <p><b>토</b> 부산역 → 전포 골목 옷 구경 → LP 카페 → 서면 캐리커쳐 → 광안리 밤바다 · 드론쇼</p>
    <p><b>일</b> 광안리 브런치 → 민락 → 해리단길 → 해운대 → 부산역 KTX</p>
    <p class="must"><span>꼭 지킬 것</span> 토요일 21:00 드론쇼 · 일요일 21:40 KTX (21:10 부산역 도착)</p>
  </div>
</section>
{day_section(DAY1, BG1)}
{day_section(DAY2, BG2, h_photo)}
{CHECK}
{CREDITS}
<p class="end hand">잘 다녀와, 우리</p>
</main>'''

CSS = open(os.path.join(HERE, "style.css"), encoding="utf-8").read()
JS = open(os.path.join(HERE, "app.js"), encoding="utf-8").read()
TITLE = "부산, 둘이 걷는 겨울"

# ---- font subsetting ----
import re
text_only = re.sub(r"<[^>]+>", " ", body.replace('base64,', ' '))
text_only = re.sub(r"data:image/jpeg;base64,[A-Za-z0-9+/=]+", "", body)
chars = set(html.unescape(re.sub(r"<[^>]+>", " ", text_only))) | set(TITLE) | set(JS) | set(CSS)
chars |= set(" 0123456789:.,·—–-→↗↙↑←⟲＋－()[]「」'\"!?%/~&ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz")
textset = "".join(sorted(c for c in chars if ord(c) >= 32))

def sub(src, flavor="woff2"):
    f = TTFont(src)
    opts = subset.Options(); opts.flavor = flavor; opts.layout_features = ["*"]; opts.name_IDs = ["*"]
    s = subset.Subsetter(opts); s.populate(text=textset); s.subset(f)
    buf = io.BytesIO(); f.flavor = flavor; f.save(buf)
    return base64.b64encode(buf.getvalue()).decode()

fonts = f'''
@font-face{{font-family:"Pen";src:url(data:font/woff2;base64,{sub(font("pen.ttf"))}) format("woff2");font-display:block}}
@font-face{{font-family:"NG";font-weight:400;src:url(data:font/woff2;base64,{sub(font("gothic.ttf"))}) format("woff2")}}
@font-face{{font-family:"NG";font-weight:700;src:url(data:font/woff2;base64,{sub(font("gothicb.ttf"))}) format("woff2")}}
'''

import hashlib
def h(x): return "'sha256-" + base64.b64encode(hashlib.sha256(x.encode()).digest()).decode() + "'"
STYLE = fonts + CSS
CSP = ("default-src 'none'; img-src data:; font-src data:; style-src " + h(STYLE) +
       "; script-src " + h(JS) + "; base-uri 'none'; form-action 'none'")
doc = f'''<!DOCTYPE html>
<html lang="ko">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<meta name="theme-color" content="#f5eedd">
<meta http-equiv="Content-Security-Policy" content="{CSP}">
<title>{TITLE}</title>
<style>{STYLE}</style>
</head>
<body>{body}
<script>{JS}</script>
</body>
</html>'''
open(OUT, "w", encoding="utf-8").write(doc)
print("wrote", OUT, len(doc.encode()) // 1024, "KB; glyphs", len(textset))
