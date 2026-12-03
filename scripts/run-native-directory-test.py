"""Run native LocalSend checks on an isolated emulator, driving the real SAF picker.

Build assembleDebug/assembleDebugAndroidTest first. Requires an Android image with
DocumentsUI (standard AOSP/Google APIs, not the stripped ATD image).
"""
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
root = Path(__file__).resolve().parents[1]
report = Path(args.report).resolve()
report.parent.mkdir(parents=True, exist_ok=True)
parents = {}

def device(*words, timeout=20):
    return subprocess.run([adb, '-s', args.serial, *words], check=True, capture_output=True, timeout=timeout).stdout

def nodes():
    global parents
    device('shell', 'uiautomator', 'dump', '/sdcard/iforwarder-ui.xml')
    data = device('exec-out', 'cat', '/sdcard/iforwarder-ui.xml')
    report.with_suffix('.last-ui.xml').write_bytes(data)
    root = ET.fromstring(data)
    parents = {child: parent for parent in root.iter() for child in parent}
    return list(root.iter('node'))

def find(items, texts=(), descriptions=(), enabled=True):
    for n in items:
        if n.get('text') in texts or n.get('content-desc') in descriptions:
            # Compose exposes text children as enabled even inside a disabled button.
            # Check and tap the nearest actionable ancestor, matching user interaction.
            action = n
            while action.get('clickable') != 'true' and parents.get(action) is not None:
                action = parents[action]
            if action.get('clickable') != 'true':
                action = n
            if not enabled or action.get('enabled') != 'false':
                return action
    return None

def tap(n):
    left, top, right, bottom = map(int, re.findall(r'\d+', n.get('bounds', '')))
    device('shell', 'input', 'tap', str((left+right)//2), str((top+bottom)//2))

for apk in ['app/build/outputs/apk/debug/app-debug.apk',
            'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']:
    device('install', '-r', str(root/apk), timeout=60)
device('shell', 'svc', 'power', 'stayon', 'true')
device('shell', 'input', 'keyevent', 'KEYCODE_WAKEUP')
device('shell', 'wm', 'dismiss-keyguard')
command = [adb, '-s', args.serial, 'shell', 'am', 'instrument', '-w', '-r', '-e', 'class',
           'com.lanbing.smsforwarder.localsend.LocalSendNativeTlsTest',
           'com.lanbing.smsforwarder.bark.preview.test/androidx.test.runner.AndroidJUnitRunner']
phase = 'first-prompt'
opened_roots = False
entered_documents = False
last_state = None
deadline = time.monotonic()+180
with report.open('wb') as log:
    process = subprocess.Popen(command, stdout=log, stderr=subprocess.STDOUT)
    try:
        while process.poll() is None and time.monotonic() < deadline:
            try:
                items = nodes()
            except (subprocess.SubprocessError, ET.ParseError):
                time.sleep(1)
                continue
            packages = {n.get('package') for n in items}
            current_state = (phase, sorted(packages), [n.get('text') or n.get('content-desc') for n in items if n.get('text') or n.get('content-desc')])
            if current_state != last_state:
                print(current_state, flush=True)
                last_state = current_state
            fullscreen_tip = find(items, texts=('Got it', '知道了'))
            if 'com.android.systemui' in packages and fullscreen_tip is not None:
                tap(fullscreen_tip)
                continue
            status = report.read_text()
            view = re.search(r'directoryViewReady=([\w-]+)', status)
            view_file = re.search(r'directoryViewFile=([^\r\n]+)', status)
            if phase == 'completed' and view is not None and view_file is not None:
                if 'com.android.documentsui' in packages and any(n.get('text') == view_file.group(1) for n in items):
                    report.with_suffix('.view-selected-directory.png').write_bytes(device('exec-out', 'screencap', '-p'))
                    device('shell', 'am', 'broadcast', '-a', 'com.lanbing.smsforwarder.bark.preview.NATIVE_DIRECTORY_VIEW',
                           '-p', 'com.lanbing.smsforwarder.bark.preview', '--es', 'nonce', view.group(1))
                    device('shell', 'input', 'keyevent', 'KEYCODE_BACK'); phase = 'completed-viewed'
                continue
            choose = find(items, texts=('选择保存目录',))
            if phase == 'first-prompt' and choose is not None:
                report.with_suffix('.first-prompt.png').write_bytes(device('exec-out', 'screencap', '-p'))
                tap(choose); phase = 'cancel-picker'
            elif phase == 'cancel-picker' and 'com.android.documentsui' in packages:
                device('shell', 'input', 'keyevent', 'KEYCODE_BACK'); phase = 'confirm-cancel'
            elif phase == 'confirm-cancel' and choose is not None:
                receive = find(items, texts=('接收',), enabled=False)
                if receive is None or receive.get('enabled') != 'false':
                    raise RuntimeError('Cancelling the picker must leave Receive disabled.')
                tap(choose); phase = 'choose-directory'
            elif phase == 'confirm-cancel' and 'com.android.documentsui' in packages:
                device('shell', 'input', 'keyevent', 'KEYCODE_BACK')
            elif phase == 'choose-directory' and 'com.android.documentsui' in packages:
                use = find(items, texts=('USE THIS FOLDER', 'Use this folder', '使用此文件夹'))
                documents = find(items, texts=('Documents', '文档'))
                if use is not None and (entered_documents or documents is not None):
                    tap(use); phase = 'permission-or-receive'
                elif documents is not None:
                    tap(documents); entered_documents = True
                elif not opened_roots:
                    menu = find(items, descriptions=('Show roots', '显示根目录', '打开导航抽屉'))
                    if menu is not None: tap(menu); opened_roots = True
                else:
                    internal = find(items, texts=('Internal storage', '内部存储空间', '内部存储', 'sdk_gphone64_arm64', 'sdk_phone64_arm64'))
                    if internal is not None: tap(internal); opened_roots = False
            elif phase == 'permission-or-receive':
                allow = find(items, texts=('ALLOW', 'Allow', '允许'))
                if allow is not None:
                    tap(allow)
                elif choose is None:
                    receive = find(items, texts=('接收',))
                    if receive is not None:
                        report.with_suffix('.ready-to-receive.png').write_bytes(device('exec-out', 'screencap', '-p'))
                        tap(receive); phase = 'completed'
            time.sleep(.5)
        if process.poll() is None:
            raise TimeoutError('Native directory flow did not finish; inspect the saved UI dump.')
        process.wait(timeout=10)
    finally:
        if process.poll() is None: process.terminate()
text = report.read_text()
if phase != 'completed-viewed' or 'directoryViewVerified=true' not in text or 'OK (6 tests)' not in text or 'FAILURES!!!' in text:
    raise RuntimeError('Native checks failed; see '+str(report))
print('Passed 6 native checks, including real picker cancellation, persisted directory grant and file transfer.')
