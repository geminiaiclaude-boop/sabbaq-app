#!/usr/bin/env python3
"""Runs the Compose instrumentation flow tests on the booted CI emulator.

`am instrument` exits 0 even when tests fail, so the result is decided from its
output: the run must end with "OK (N tests)" and contain no FAILURES section.
"""
import argparse
import pathlib
import re
import subprocess
import time

parser = argparse.ArgumentParser()
parser.add_argument('--apk', required=True)
parser.add_argument('--test-apk', required=True)
parser.add_argument('--out', required=True)
# The app under test; the administration app's flows run with this script too (Gemini 279 #95).
parser.add_argument('--package', default='app.sabbaq.driver.debug')
args = parser.parse_args()
out = pathlib.Path(args.out)
out.mkdir(parents=True, exist_ok=True)


def adb(*params, timeout=600, retries=2):
    # A moment where adb loses the emulator is tried again (audit 07 N-04: it failed the whole suite).
    for attempt in range(retries + 1):
        try:
            return subprocess.check_output(['adb', *params], timeout=timeout, text=True, stderr=subprocess.STDOUT)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            if attempt == retries:
                raise
            subprocess.run(['adb', 'wait-for-device'], timeout=120)
            time.sleep(3)


adb('wait-for-device')
print(adb('install', '-r', '-t', args.apk), flush=True)
print(adb('install', '-r', '-t', args.test_apk), flush=True)
# The flows assert the Arabic UI. Dialog windows read the activity's own resources, so the
# app process itself must start in Arabic (per-app locale, API 33+), as on an Arabic device.
adb('shell', 'cmd', 'locale', 'set-app-locales', args.package, '--user', '0', '--locales', 'ar')
result = adb('shell', 'am', 'instrument', '-w', '-r',
             f'{args.package}.test/androidx.test.runner.AndroidJUnitRunner', retries=0)
(out / 'instrumentation.txt').write_text(result)
print(result[-4000:], flush=True)

passed = re.search(r'OK \((\d+) tests?\)', result)
assert passed and 'FAILURES!!!' not in result and 'INSTRUMENTATION_FAILED' not in result, \
    'Compose flow tests failed; see ui-screenshots/flow-tests/instrumentation.txt'
assert int(passed.group(1)) > 0, 'No flow tests ran'
print(f'Flow tests passed: {passed.group(1)}', flush=True)
