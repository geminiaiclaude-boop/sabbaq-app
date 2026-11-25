"""Installs the administration app's debug APK on the CI emulator and proves it starts (review 2026-11-24: the admin app
was launched nowhere before the owner installed it): the activity reaches the screen, its process stays alive, its
sign-in page is drawn («الدخول إلى الإدارة» / «Sign in to the administration»), and no crash is logged. A screenshot
and the log are kept as evidence. No account or network service is used.
Usage: python3 scripts/admin_ui_smoke.py --apk <admin-debug.apk> --package app.sabbaq.admin.debug --out <dir>
"""
import argparse
import os
import subprocess
import sys
import time

parser = argparse.ArgumentParser()
parser.add_argument('--apk', required=True)
parser.add_argument('--package', required=True)
parser.add_argument('--out', required=True)
args = parser.parse_args()
os.makedirs(args.out, exist_ok=True)


def adb(*params, binary=False, timeout=60, retries=2):
    for attempt in range(retries + 1):
        try:
            return subprocess.check_output(['adb', *params], timeout=timeout, text=not binary, stderr=subprocess.STDOUT)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            if attempt == retries:
                raise
            subprocess.run(['adb', 'wait-for-device'], timeout=60)
            time.sleep(2)


def fail(message):
    print('ADMIN SMOKE FAILED: ' + message, flush=True)
    with open(os.path.join(args.out, 'logcat.txt'), 'w', encoding='utf-8') as f:
        f.write(adb('logcat', '-d', '-v', 'time'))
    sys.exit(1)


adb('wait-for-device')
adb('install', '-r', '-g', args.apk, timeout=240)
adb('logcat', '-c')
adb('shell', 'am', 'start', '-W', '-n', f'{args.package}/app.sabbaq.admin.AdminActivity', timeout=90)

signin = ('الدخول إلى الإدارة', 'Sign in to the administration')


def drawn_by_app(xml):
    """The sign-in words in a node of the app itself, not anywhere in the dump (audit 07 M-02)."""
    try:
        import xml.etree.ElementTree as ET
        root = ET.fromstring(xml)
    except Exception:
        return False
    for node in root.iter('node'):
        if node.get('package') != args.package:
            continue
        words = (node.get('text') or '') + ' ' + (node.get('content-desc') or '')
        if any(s in words for s in signin):
            return True
    return False


seen = ''
for _ in range(30):
    time.sleep(2)
    # A dump that fails once (uiautomator busy) is tried again on the next round, not the end of the run.
    try:
        adb('shell', 'uiautomator', 'dump', '/sdcard/admin-ui.xml', timeout=60)
        seen = adb('shell', 'cat', '/sdcard/admin-ui.xml')
    except subprocess.CalledProcessError:
        continue
    if drawn_by_app(seen):
        break
with open(os.path.join(args.out, 'admin-ui.xml'), 'w', encoding='utf-8') as f:
    f.write(seen)
with open(os.path.join(args.out, 'admin-start.png'), 'wb') as f:
    f.write(adb('exec-out', 'screencap', '-p', binary=True))

log = adb('logcat', '-d', '-v', 'time')
with open(os.path.join(args.out, 'logcat.txt'), 'w', encoding='utf-8') as f:
    f.write(log)
# Only this app's crash: «Process: <package>» in an AndroidRuntime block (audit 07 M-02: the package's name is in the
# start lines anyway, so any system process's crash failed the run).
lines = log.splitlines()
crash = [l for l in lines if 'AndroidRuntime' in l and 'E/' in l and f'Process: {args.package}' in l]
if crash:
    fail('a crash was logged: ' + crash[0])
try:
    alive = adb('shell', 'pidof', args.package, retries=0).strip()
except subprocess.CalledProcessError:
    alive = ''
if not alive:
    fail('the process is not running after the start')
if not drawn_by_app(seen):
    fail('the sign-in page was not drawn')
print('admin app started and drew its sign-in page', flush=True)
