"""가상 기기에 설치하고, 근무를 옮기고, 위젯을 홈 화면에 놓아 화면을 찍는다."""
import base64, datetime, json, os, re, subprocess, sys, time
os.makedirs('shots', exist_ok=True)
def adb(*a, raw=False):
    r = subprocess.run(['adb', *a], capture_output=True, timeout=60)
    return r.stdout if raw else r.stdout.decode('utf-8', 'replace') + r.stderr.decode('utf-8', 'replace')
def shot(n): open(f'shots/{n}.png', 'wb').write(adb('exec-out', 'screencap', '-p', raw=True))
def nodes():
    adb('shell', 'uiautomator', 'dump', '/sdcard/u.xml')
    x = adb('shell', 'cat', '/sdcard/u.xml')
    return [(m[1], m[2], [int(v) for v in m.group(3, 4, 5, 6)]) for m in re.finditer(r'text="([^"]*)"[^>]*?content-desc="([^"]*)"[^>]*?bounds="\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]"', x)]
def find(pat, wait=30):
    end = time.time() + wait
    while True:
        for t, c, b in nodes():
            if (re.search(pat, t) or re.search(pat, c)) and b[3] > b[1]: return t or c, b
        if time.time() > end: return None
        time.sleep(1)
def tap(pat, wait=30):
    f = find(pat, wait)
    if not f: shot('fail'); print('못 찾음:', pat, nodes()); print(adb('logcat', '-d', '-t', '4000', 'chromium:V', 'AndroidRuntime:E', '*:S')[-6000:]); sys.exit(1)
    b = f[1]; adb('shell', 'input', 'tap', str((b[0] + b[2]) // 2), str((b[1] + b[3]) // 2)); time.sleep(1.5)
for _ in range(60):
    if '1 received' in adb('shell', 'ping', '-c', '1', '-W', '1', 'polestar1318-sys.github.io'): break
    time.sleep(1)
print(adb('install', '-r', 'shift.apk'))
day = (datetime.datetime.strptime(adb('shell', 'date', '+%Y-%m-%d').strip(), '%Y-%m-%d') - datetime.datetime(1970, 1, 1)).days
state = {'shifts': [{'id': 'a', 'name': '주간', 'short': '주', 'color': '#f5a30a', 'off': False}, {'id': 'c', 'name': '야간', 'short': '야', 'color': '#5468e0', 'off': False}, {'id': 'd', 'name': '휴무', 'short': '휴', 'color': '#ee5d62', 'off': True}],
         'pattern': ['c', 'c', 'd', 'a', 'a', 'd'], 'anchor': day, 'overrides': {}, 'marks': {}, 'notes': {}, 'setup': True, 'theme': 'sky', 'look': 'light'}
d = base64.urlsafe_b64encode(json.dumps(state, ensure_ascii=False).encode()).decode().rstrip('=')
print(adb('shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', f'shiftapp://import?d={d}', 'kr.shiftapp'))
def fail(m): shot('fail'); print(m, nodes()); print(adb('logcat', '-d', '-t', '4000', 'chromium:V', 'AndroidRuntime:E', '*:S')[-6000:]); sys.exit(1)
if not find(r'2일 뒤', 60): fail('옮긴 근무가 안 보임')
shot('1_app')
print('두 번째 옮기기:', adb('shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', f'shiftapp://import?d={d}', 'kr.shiftapp'))
tap(r'^바꾸기$'); time.sleep(3)
if not find(r'2일 뒤', 20): fail('두 번째 옮기기 실패')
tap(r'^설정$'); shot('2_set')
for _ in range(6):
    if find(r'지역 고르기', 1): break
    adb('shell', 'input', 'swipe', '500', '1600', '500', '900', '400')
tap(r'지역 고르기'); time.sleep(1); shot('3_city')
for _ in range(3):
    if find(r'^(강릉)$', 1): break
    adb('shell', 'input', 'swipe', '500', '1600', '500', '1000', '400')
tap(r'^강릉$')
tap(r'홈 화면에 위젯 놓기'); time.sleep(2); shot('4_pin')
tap(r'(?i)^(add to home screen|홈 화면에 추가|add automatically|add)$')
time.sleep(12); adb('shell', 'input', 'keyevent', 'HOME'); time.sleep(3); shot('5_home')
w = find(r'야간, 다음 휴무 2일 뒤', 40)
if not w:
    for _ in range(3):
        adb('shell', 'input', 'swipe', '900', '1200', '150', '1200', '200'); time.sleep(2)
        w = find(r'야간, 다음 휴무 2일 뒤', 3)
        if w: break
shot('5_home')
if not w: print('위젯이 안 보임', nodes()); print(adb('logcat', '-d', '-t', '200', '*:E')); sys.exit(1)
print('위젯:', w)
if '강릉' not in w[0]: print('날씨가 없음'); sys.exit(1)
crash = adb('logcat', '-d', '-b', 'crash')
if 'kr.shiftapp' in crash: print(crash); sys.exit(1)
print('통과')
