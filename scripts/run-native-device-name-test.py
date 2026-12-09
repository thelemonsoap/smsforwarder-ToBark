"""Edit the unified device name through the real UI on the isolated SDK emulator."""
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
if not re.fullmatch(r'emulator-\d+', args.serial): parser.error('Only the isolated emulator is supported.')
adb = str(Path(args.adb).resolve())
root = Path(__file__).resolve().parents[1]
report = Path(args.report).resolve()
report.parent.mkdir(parents=True, exist_ok=True)
parents = {}

def device(*words, timeout=25):
    return subprocess.run([adb, '-s', args.serial, *words], capture_output=True, check=True, timeout=timeout).stdout

def nodes():
    global parents
    device('shell', 'uiautomator', 'dump', '/sdcard/iforwarder-device-name-ui.xml')
    data = device('exec-out', 'cat', '/sdcard/iforwarder-device-name-ui.xml')
    report.with_suffix('.last-ui.xml').write_bytes(data)
    tree = ET.fromstring(data)
    parents = {child: parent for parent in tree.iter() for child in parent}
    return list(tree.iter('node'))

def find(items, text):
    for node in reversed(items):
        if node.get('text') == text or node.get('content-desc') == text:
            action = node
            while action.get('clickable') != 'true' and parents.get(action) is not None: action = parents[action]
            if action.get('clickable') == 'true' and action.get('enabled') != 'false': return action
    return None

def tap(node):
    a,b,c,d = map(int,re.findall(r'\d+', node.get('bounds', '')))
    device('shell', 'input', 'tap', str((a+c)//2), str((b+d)//2))

for path in ['app/build/outputs/apk/debug/app-debug.apk', 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']:
    device('install', '-r', str(root/path), timeout=60)
device('shell', 'svc', 'power', 'stayon', 'true')
device('shell', 'input', 'keyevent', 'KEYCODE_WAKEUP')
device('shell', 'wm', 'dismiss-keyguard')
cmd = [adb, '-s', args.serial, 'shell', 'am', 'instrument', '-w', '-r', '-e', 'class',
       'com.lanbing.smsforwarder.DeviceNameNativeTest',
       'com.lanbing.smsforwarder.bark.preview.test/androidx.test.runner.AndroidJUnitRunner']
phase = 'settings'; last = None; deadline = time.monotonic()+145
with report.open('wb') as log:
    process = subprocess.Popen(cmd, stdout=log, stderr=subprocess.STDOUT)
    try:
        while process.poll() is None and time.monotonic() < deadline:
            if 'deviceNameUiReady=true' not in report.read_text(): time.sleep(.3); continue
            try: items = nodes()
            except (subprocess.SubprocessError, ET.ParseError): time.sleep(.3); continue
            labels = [n.get('text') or n.get('content-desc') for n in items if n.get('text') or n.get('content-desc')]
            current = (phase,labels)
            if current != last: print(current,flush=True); last = current
            tip = find(items, 'Got it') or find(items, '知道了')
            if tip is not None: tap(tip); continue
            if phase == 'settings' and find(items,'设置') is not None:
                tap(find(items,'设置')); phase = 'entry'
            elif phase == 'entry':
                row = find(items,'设备名称')
                if row is not None: tap(row); phase = 'edit'
                else:
                    a,b,c,d = map(int,re.findall(r'\d+',items[0].get('bounds','')))
                    device('shell','input','swipe',str((a+c)//2),str(b+(d-b)*7//10),str((a+c)//2),str(b+(d-b)*4//10),'400')
            elif phase == 'edit':
                field = next((n for n in items if n.get('class') == 'android.widget.EditText'),None)
                if field is not None:
                    tap(field)
                    device('shell','input','keyevent','KEYCODE_MOVE_END')
                    device('shell','input','keyevent',*(['KEYCODE_DEL']*65))
                    device('shell','input','text','iForwarder-native-unified'); phase = 'save'
            elif phase == 'save':
                save = find(items,'保存名称')
                if save is not None:
                    report.with_suffix('.settings.png').write_bytes(device('exec-out','screencap','-p'))
                    tap(save); phase = 'verified'
            time.sleep(.3)
        process.wait(timeout=5)
        result=report.read_text()
        if process.returncode != 0 or 'OK (1 test)' not in result or 'unifiedDeviceNameVerified=true' not in result or 'encryptedMessageKinds=14' not in result:
            raise RuntimeError(result)
    finally:
        if process.poll() is None: process.terminate(); process.wait(timeout=10)
print('Verified one live name in settings, TLS discovery and 14 encrypted message kinds without restarting.',flush=True)
