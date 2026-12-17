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

def long_press(node):
    left, top, right, bottom = map(int, re.findall(r'\d+', node.get('bounds', '')))
    x, y = str((left+right)//2), str((top+bottom)//2)
    device('shell', 'input', 'swipe', x, y, x, y, '700')

def scroll(items):
    left, top, right, bottom = map(int, re.findall(r'\d+', items[0].get('bounds', '')))
    device('shell', 'input', 'swipe', str((left+right)//2), str(top+(bottom-top)*7//10),
           str((left+right)//2), str(top+(bottom-top)*4//10), '400')

def unobscured(node, items):
    if node is None: return False
    bounds = list(map(int, re.findall(r'\d+', node.get('bounds', ''))))
    frame = list(map(int, re.findall(r'\d+', items[0].get('bounds', ''))))
    return len(bounds) == 4 and len(frame) == 4 and bounds[3] > bounds[1] and bounds[1] > frame[1]+(frame[3]-frame[1])*.15 and bounds[3] < frame[1]+(frame[3]-frame[1])*.8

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
device('shell', 'input', 'keyevent', 'KEYCODE_HOME')
command = [adb, '-s', args.serial, 'shell', 'am', 'instrument', '-w', '-r', '-e', 'class',
           'com.lanbing.smsforwarder.ReceivedFileNativeTest',
           '-e', 'session', session,
           package+'.test/androidx.test.runner.AndroidJUnitRunner']
phase = 'receive'
last = None
deadline = time.monotonic()+240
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
            if 'com.android.documentsui' in packages and phase not in ('all', 'finished'):
                raise RuntimeError('Opening a received file incorrectly opened the file manager.')
            tip = find(items, 'Got it', '知道了')
            if 'com.android.systemui' in packages and tip is not None:
                tap(tip)
                continue
            if phase == 'receive':
                install = find(items, '安装')
                if install is not None:
                    if unobscured(install, items):
                        assert any(re.fullmatch(r'接收于 \d{4}-\d{2}-\d{2} \d{2}:\d{2}', label) for label in labels)
                        print('Received time labels verified in the real receive page.', flush=True)
                        capture('.receive'); tap(install); phase = 'permission'
                    else: scroll(items)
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
                    capture('.pdf-viewer'); verified('pdf'); device('shell', 'input', 'keyevent', 'KEYCODE_BACK'); phase = 'hide-start'
                elif find(items, '直接打开测试.pdf') is not None:
                    row = find(items, '直接打开测试.pdf')
                    if unobscured(row, items): tap(row)
                    else: scroll(items)
                elif find(items, 'iForwarder PDF 验证查看器') is not None:
                    tap(find(items, 'iForwarder PDF 验证查看器'))
                elif find(items, 'Just once', 'JUST ONCE', '仅此一次') is not None:
                    tap(find(items, 'Just once', 'JUST ONCE', '仅此一次'))
            elif phase == 'hide-start':
                row = find(items, '可隐藏的文件.txt')
                if unobscured(row, items): long_press(row); phase = 'hide-actions'
                else: scroll(items)
            elif phase == 'hide-actions' and find(items, '隐藏') is not None:
                capture('.long-press'); tap(find(items, '隐藏')); phase = 'hide-check'
            elif phase == 'hide-check' and '已接收的文件 · 2' in labels:
                assert not any('更早的文件' in label or label == '可隐藏的文件.txt' for label in labels)
                capture('.hidden'); verified('hidden'); phase = 'delete-start'
            elif phase == 'delete-start' and find(items, '直接安装测试.apk') is not None:
                row = find(items, '直接安装测试.apk')
                if unobscured(row, items): long_press(row); phase = 'delete-actions'
                else: scroll(items)
            elif phase == 'delete-actions' and find(items, '删除') is not None:
                tap(find(items, '删除')); phase = 'delete-confirm'
            elif phase == 'delete-confirm' and '删除文件？' in labels:
                capture('.delete-confirm'); tap(find(items, '删除')); phase = 'delete-check'
            elif phase == 'delete-check' and '已接收的文件 · 1' in labels:
                assert not any('更早的文件' in label or label == '直接安装测试.apk' for label in labels)
                capture('.deleted'); verified('deleted'); phase = 'view-all'
            elif phase == 'view-all':
                button = find(items, '查看全部')
                if unobscured(button, items): tap(button); phase = 'all'
                else: scroll(items)
            elif phase == 'all' and 'com.android.documentsui' in packages:
                assert not any('.part-' in label or 'private-sentinel' in label for label in labels)
                if all(any(name in label for label in labels) for name in ['可隐藏的文件.txt', '更早的文件1.txt', '更早的文件2.txt', '直接打开测试.pdf']):
                    capture('.view-all'); verified('all'); phase = 'finished'
            time.sleep(.3)
        process.wait(timeout=5)
        result = report.read_text()
        if process.returncode != 0 or 'OK (1 test)' not in result or 'FAILURES!!!' in result:
            raise RuntimeError(result)
        assert 'receivedInstallerVerified=true' in result and 'receivedPdfVerified=true' in result and 'receivedManagementVerified=true' in result
    finally:
        if process.poll() is None:
            process.terminate(); process.wait(timeout=10)
        device('shell', 'cmd', 'appops', 'set', package, 'REQUEST_INSTALL_PACKAGES', 'default')
print('Verified APK/PDF opening, protected roots, fixed three slots, persistent hide, actual deletion, View all in Files and unchanged process.', flush=True)
