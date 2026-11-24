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
seen = ''
for _ in range(30):
    time.sleep(2)
    adb('shell', 'uiautomator', 'dump', '/sdcard/admin-ui.xml', timeout=60)
    seen = adb('shell', 'cat', '/sdcard/admin-ui.xml')
    if any(s in seen for s in signin):
        break
with open(os.path.join(args.out, 'admin-ui.xml'), 'w', encoding='utf-8') as f:
    f.write(seen)
with open(os.path.join(args.out, 'admin-start.png'), 'wb') as f:
    f.write(adb('exec-out', 'screencap', '-p', binary=True))

log = adb('logcat', '-d', '-v', 'time')
with open(os.path.join(args.out, 'logcat.txt'), 'w', encoding='utf-8') as f:
    f.write(log)
crash = [l for l in log.splitlines() if ('FATAL EXCEPTION' in l or 'AndroidRuntime' in l) and 'E/' in l]
if crash and args.package in log:
    fail('a crash was logged: ' + crash[0])
try:
    alive = adb('shell', 'pidof', args.package, retries=0).strip()
except subprocess.CalledProcessError:
    alive = ''
if not alive:
    fail('the process is not running after the start')
if not any(s in seen for s in signin):
    fail('the sign-in page was not drawn')
print('admin app started and drew its sign-in page', flush=True)
