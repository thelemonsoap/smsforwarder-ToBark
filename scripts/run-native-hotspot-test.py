"""Verify passive hotspot detection using real AP events on an isolated SDK emulator."""
from pathlib import Path
import argparse
import re
import subprocess
import time
import xml.etree.ElementTree as ET

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--adb', required=True)
parser.add_argument('--serial', required=True)
parser.add_argument('--report', required=True)
args = parser.parse_args()
if not re.fullmatch(r'emulator-\d+', args.serial):
    parser.error('This fixture only operates on an isolated emulator.')
adb = str(Path(args.adb).resolve())
report = Path(args.report).resolve()
report.parent.mkdir(parents=True, exist_ok=True)
root = Path(__file__).resolve().parents[1]

def device(*words, timeout=30):
    return subprocess.run([adb, '-s', args.serial, *words], capture_output=True, check=True, timeout=timeout).stdout.decode()

def ui_nodes():
    device('shell', 'uiautomator', 'dump', '/sdcard/iforwarder-hotspot-ui.xml')
    return ET.fromstring(device('exec-out', 'cat', '/sdcard/iforwarder-hotspot-ui.xml'))

def tap(node):
    left, top, right, bottom = map(int, re.findall(r'\d+', node.get('bounds', '')))
    device('shell', 'input', 'tap', str((left+right)//2), str((top+bottom)//2))

def screenshot(suffix):
    data = subprocess.run([adb, '-s', args.serial, 'exec-out', 'screencap', '-p'], capture_output=True, check=True).stdout
    report.with_suffix(suffix+'.png').write_bytes(data)

for apk in ['app/build/outputs/apk/debug/app-debug.apk', 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']:
    device('install', '-r', str(root / apk), timeout=60)
device('shell', 'cmd', 'wifi', 'stop-softap')
command = [adb, '-s', args.serial, 'shell', 'am', 'instrument', '-w', '-r', '-e', 'class',
    'com.lanbing.smsforwarder.HotspotNativeTest', 'com.lanbing.smsforwarder.bark.preview.test/androidx.test.runner.AndroidJUnitRunner']
phase = 'ui'
ui_phase = 'settings'
deadline = time.monotonic() + 150
with report.open('wb') as log:
    process = subprocess.Popen(command, stdout=log, stderr=subprocess.STDOUT)
    try:
        while process.poll() is None and time.monotonic() < deadline:
            text = report.read_text()
            if phase == 'ui' and 'hotspotUiReady=true' in text:
                root_ui = ui_nodes()
                nodes = list(root_ui.iter('node'))
                def label(value):
                    return next((n for n in reversed(nodes) if n.get('text') == value), None)
                if label('Got it') is not None:
                    tap(label('Got it'))
                elif label('跳过，仅提醒开启') is not None:
                    screenshot('.first-prompt'); tap(label('跳过，仅提醒开启')); ui_phase = 'skipped'
                elif ui_phase == 'skipped':
                    if any('尚未填写热点资料' in n.get('text', '') for n in nodes):
                        screenshot('.skipped-settings'); phase = 'first'
                elif label('热点开启时推送') is not None:
                    parents = {c: p for p in root_ui.iter() for c in p}
                    row = label('热点开启时推送')
                    while row is not None and not any(n.get('checkable') == 'true' for n in row.iter()):
                        row = parents.get(row)
                    if row is not None: tap(next(n for n in row.iter() if n.get('checkable') == 'true'))
                elif label('Wi-Fi 热点提醒') is not None:
                    tap(label('Wi-Fi 热点提醒'))
                elif label('设置') is not None:
                    tap(label('设置'))
            if 'hotspotReady='+phase in text:
                if phase == 'second':
                    print(device('shell', 'cmd', 'wifi', 'stop-softap'), flush=True)
                    time.sleep(1)
                print(device('shell', 'cmd', 'wifi', 'start-softap', 'iForwarderNativeFixture', 'wpa2', 'NativeFixture472'), flush=True)
                phase = 'second' if phase == 'first' else 'done'
            time.sleep(.5)
        if process.poll() is None:
            raise TimeoutError('Native AP event check did not finish.')
    finally:
        if process.poll() is None: process.terminate()
        device('shell', 'cmd', 'wifi', 'stop-softap')
if phase != 'done' or 'OK (1 test)' not in report.read_text():
    raise RuntimeError('Native hotspot check failed; inspect '+str(report))
print('Passed real system hotspot events with skipped details and optional encrypted-at-rest password.')
