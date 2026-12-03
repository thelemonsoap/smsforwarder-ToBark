"""Verify received APK/PDF opening on an isolated emulator, through the real system UI.

The APK installation is cancelled. The PDF is opened in a separate test APK's
viewer, which checks the MIME type and actually reads the temporary content grant.
"""
from pathlib import Path
import argparse
import re
import subprocess
import time
import xml.etree.ElementTree as ET
import uuid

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
package = 'com.lanbing.smsforwarder.bark.preview'
session = str(uuid.uuid4())
parents = {}

def device(*words, timeout=25):
    return subprocess.run([adb, '-s', args.serial, *words], check=True, capture_output=True, timeout=timeout).stdout

def nodes():
    global parents
    device('shell', 'uiautomator', 'dump', '/sdcard/iforwarder-received-ui.xml')
    data = device('exec-out', 'cat', '/sdcard/iforwarder-received-ui.xml')
    report.with_suffix('.last-ui.xml').write_bytes(data)
    ui = ET.fromstring(data)
    parents = {child: parent for parent in ui.iter() for child in parent}
    return list(ui.iter('node'))

def find(items, *texts):
    for node in reversed(items):
        if node.get('text') in texts or node.get('content-desc') in texts:
            action = node
            while action.get('clickable') != 'true' and parents.get(action) is not None:
                action = parents[action]
            if action.get('clickable') == 'true' and action.get('enabled') != 'false':
                return action
    return None

def tap(node):
    left, top, right, bottom = map(int, re.findall(r'\d+', node.get('bounds', '')))
    device('shell', 'input', 'tap', str((left + right)//2), str((top + bottom)//2))

def capture(suffix):
    report.with_suffix(suffix+'.png').write_bytes(device('exec-out', 'screencap', '-p'))

def verified(phase):
    device('shell', 'am', 'broadcast', '-a', package+'.NATIVE_RECEIVED_FLOW', '-p', package,
           '--es', 'session', session, '--es', 'phase', phase)

for apk in ['app/build/outputs/apk/debug/app-debug.apk', 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']:
    device('install', '-r', str(root/apk), timeout=60)
device('shell', 'am', 'force-stop', package)
device('shell', 'cmd', 'appops', 'set', package, 'REQUEST_INSTALL_PACKAGES', 'default')
device('shell', 'svc', 'power', 'stayon', 'true')
device('shell', 'input', 'keyevent', 'KEYCODE_WAKEUP')
device('shell', 'wm', 'dismiss-keyguard')
command = [adb, '-s', args.serial, 'shell', 'am', 'instrument', '-w', '-r', '-e', 'class',
           'com.lanbing.smsforwarder.ReceivedFileNativeTest',
           '-e', 'session', session,
           package+'.test/androidx.test.runner.AndroidJUnitRunner']
phase = 'receive'
last = None
deadline = time.monotonic()+170
with report.open('wb') as log:
    process = subprocess.Popen(command, stdout=log, stderr=subprocess.STDOUT)
    try:
        while process.poll() is None and time.monotonic() < deadline:
            output = report.read_text()
            if 'receivedFilesReady=true' not in output:
                time.sleep(.3)
                continue
            try:
                items = nodes()
            except (subprocess.SubprocessError, ET.ParseError):
                time.sleep(.5)
                continue
            packages = {n.get('package') for n in items}
            labels = [n.get('text') or n.get('content-desc') for n in items if n.get('text') or n.get('content-desc')]
            state = (phase, sorted(packages), labels)
            if state != last:
                print(state, flush=True); last = state
            if 'com.android.documentsui' in packages:
                raise RuntimeError('Opening a received file incorrectly opened the file manager.')
            tip = find(items, 'Got it', '知道了')
            if 'com.android.systemui' in packages and tip is not None:
                tap(tip)
                continue
            if phase == 'receive':
                install = find(items, '安装')
                if install is not None:
                    capture('.receive'); tap(install); phase = 'permission'
                elif find(items, '允许接收') is None and find(items, '接收') is not None:
                    tap(find(items, '接收'))
                elif find(items, '传输') is not None:
                    tap(find(items, '传输'))
            elif phase == 'permission':
                settings = find(items, '前往设置')
                if settings is not None:
                    capture('.permission-prompt'); tap(settings); phase = 'system-settings'
            elif phase == 'system-settings' and 'com.android.settings' in packages:
                switches = [n for n in items if n.get('checkable') == 'true']
                if switches:
                    switch = switches[0]
                    if switch.get('checked') != 'true': tap(switch)
                    capture('.system-settings'); device('shell', 'input', 'keyevent', 'KEYCODE_BACK'); phase = 'installer'
            elif phase == 'installer' and any('packageinstaller' in p.lower() for p in packages):
                cancel = find(items, 'Cancel', 'CANCEL', '取消')
                if cancel is not None and any('iForwarder' in label for label in labels):
                    capture('.installer'); verified('installer'); tap(cancel); phase = 'pdf'
            elif phase == 'pdf':
                if any('iForwarder PDF 直接打开验证通过' in label for label in labels):
                    capture('.pdf-viewer'); verified('pdf'); phase = 'finished'
                elif find(items, '打开') is not None:
                    tap(find(items, '打开'))
                elif find(items, 'iForwarder PDF 验证查看器') is not None:
                    tap(find(items, 'iForwarder PDF 验证查看器'))
                elif find(items, 'Just once', 'JUST ONCE', '仅此一次') is not None:
                    tap(find(items, 'Just once', 'JUST ONCE', '仅此一次'))
            time.sleep(.3)
        process.wait(timeout=5)
        result = report.read_text()
        if process.returncode != 0 or 'OK (1 test)' not in result or 'FAILURES!!!' in result:
            raise RuntimeError(result)
        assert 'receivedInstallerVerified=true' in result and 'receivedPdfVerified=true' in result
        if phase != 'finished': capture('.pdf-viewer')
    finally:
        if process.poll() is None:
            process.terminate(); process.wait(timeout=10)
        device('shell', 'cmd', 'appops', 'set', package, 'REQUEST_INSTALL_PACKAGES', 'default')
print('Verified APK installer, cross-app PDF read grant, retained files and unchanged app process.', flush=True)
