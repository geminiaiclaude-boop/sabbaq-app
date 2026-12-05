"""Installs the administration app's debug APK on the CI emulator and proves it starts (review 2026-11-24: the admin app
was launched nowhere before the owner installed it): the activity reaches the screen, its process stays alive, its
sign-in page is drawn («الدخول إلى الإدارة» / «Sign in to the administration»), and no crash is logged. A screenshot
and the log are kept as evidence. No account or network service is used.
Usage: python3 scripts/admin_ui_smoke.py --apk <admin-debug.apk> --package app.sabbaq.admin.debug --out <dir>
"""
import argparse
import atexit
import os
import re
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


log_saved = False


def save_log():
    """The emulator's log, kept whatever ended the run (Gemini 279 #94: an install or start that threw left none)."""
    global log_saved
    if log_saved:
        return
    log_saved = True
    try:
        text = subprocess.check_output(['adb', 'logcat', '-d', '-v', 'time'], timeout=60, text=True, stderr=subprocess.STDOUT)
        with open(os.path.join(args.out, 'logcat.txt'), 'w', encoding='utf-8') as f:
            f.write(text)
    except Exception as e:
        print('logcat not saved: ' + str(e), flush=True)


atexit.register(save_log)


def fail(message):
    print('ADMIN SMOKE FAILED: ' + message, flush=True)
    save_log()
    sys.exit(1)


def dismiss_system_dialogs(xml):
    """Android's own «isn't responding» of another app, or its immersive notice, closed so the app's page shows
    (as android_ui_smoke does). True when one was closed."""
    try:
        import xml.etree.ElementTree as ET
        root = ET.fromstring(xml)
    except Exception:
        return False
    for node in root.iter('node'):
        rid = node.get('resource-id')
        system_ok = rid == 'android:id/ok' and node.get('package') == 'android'
        other_anr = rid in ('android:id/aerr_close', 'android:id/aerr_wait') and node.get('package') != args.package
        if system_ok or other_anr:
            x1, y1, x2, y2 = map(int, re.findall(r'\d+', node.get('bounds', '')))
            print('dismissing system dialog ' + rid, flush=True)
            adb('shell', 'input', 'tap', str((x1 + x2) // 2), str((y1 + y2) // 2))
            time.sleep(2)
            return True
    return False


adb('wait-for-device')
# The package manager answers only after the boot ends (Gemini 279 #94: an install right after the device came up failed).
for _ in range(90):
    try:
        if adb('shell', 'getprop', 'sys.boot_completed', retries=0).strip() == '1':
            break
    except subprocess.CalledProcessError:
        pass
    time.sleep(2)
else:
    fail('the emulator did not finish booting')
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
    dismiss_system_dialogs(seen)
with open(os.path.join(args.out, 'admin-ui.xml'), 'w', encoding='utf-8') as f:
    f.write(seen)
with open(os.path.join(args.out, 'admin-start.png'), 'wb') as f:
    f.write(adb('exec-out', 'screencap', '-p', binary=True))

log = adb('logcat', '-d', '-v', 'time')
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

# Beyond the start (audit 07 M-07): what an administrator meets without an account, each step crash-checked.
DRIVER_ONLY = ('ابدأ التجربة', 'Start the trial', 'Start trial', 'اشترك الآن', 'Subscribe now')


def dump_after(seconds=2):
    for _ in range(15):
        time.sleep(seconds)
        try:
            adb('shell', 'uiautomator', 'dump', '/sdcard/admin-ui.xml', timeout=60)
            xml = adb('shell', 'cat', '/sdcard/admin-ui.xml')
        except subprocess.CalledProcessError:
            continue
        if drawn_by_app(xml):
            return xml
        dismiss_system_dialogs(xml)
    return ''


def own_crash():
    log = adb('logcat', '-d', '-v', 'time')
    return [l for l in log.splitlines() if 'AndroidRuntime' in l and 'E/' in l and f'Process: {args.package}' in l]


def app_words(xml):
    import xml.etree.ElementTree as ET
    try:
        root = ET.fromstring(xml)
    except Exception:
        return ''
    return ' '.join((n.get('text') or '') + ' ' + (n.get('content-desc') or '') for n in root.iter('node') if n.get('package') == args.package)


# 1. The administration's sign-in offers nothing of the drivers' app (no trial, no subscription).
shown = [w for w in DRIVER_ONLY if w in app_words(seen)]
if shown:
    fail('the admin sign-in shows driver-only words: ' + ', '.join(shown))
# 2. A turn of the screen keeps the page and the process.
adb('shell', 'settings', 'put', 'system', 'accelerometer_rotation', '0')
adb('shell', 'settings', 'put', 'system', 'user_rotation', '1')
turned = dump_after()
adb('shell', 'settings', 'put', 'system', 'user_rotation', '0')
if not turned:
    fail('the sign-in page was not drawn after turning the screen')
# 3. A cold start after the process is stopped draws it again.
adb('shell', 'am', 'force-stop', args.package)
adb('shell', 'am', 'start', '-W', '-n', f'{args.package}/app.sabbaq.admin.AdminActivity', timeout=90)
if not dump_after():
    fail('the sign-in page was not drawn after a cold start')
# 4. Back leaves the app without a crash.
adb('shell', 'input', 'keyevent', '4')
time.sleep(2)
crash = own_crash()
if crash:
    fail('a crash was logged after turn, restart or back: ' + crash[0])
# 5. No «application not responding» of the app in the whole run (audit 18 §7.3).
anr = [l for l in adb('logcat', '-d', '-v', 'time').splitlines() if 'ANR in ' + args.package in l]
if anr:
    fail('the app did not respond: ' + anr[0])
# 6. No push component of the drivers' app is registered for the administration app (its FCM is removed on purpose).
package = adb('shell', 'dumpsys', 'package', args.package)
firebase = [l.strip() for l in package.splitlines() if 'com.google.firebase' in l and ('Service' in l or 'Receiver' in l)]
if firebase:
    fail('a Firebase component is registered: ' + firebase[0])
with open(os.path.join(args.out, 'admin-after.png'), 'wb') as f:
    f.write(adb('exec-out', 'screencap', '-p', binary=True))
print('admin app: no driver-only offer, survives a turn, a cold start and back, no ANR, no push component', flush=True)

