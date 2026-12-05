"""Opens the administration APK that CI uploads encrypted (audit 25 H-06: the repository is public while CI runs, so
the signed administration app is never an artifact anyone can download in the clear).

CI encrypts each APK to the certificate config/admin-apk-recipient.pem (OpenSSL CMS, AES-256); only the private key
opens it. The key is kept outside the repository: C:\\Tools\\sabbaq-ops\\admin_apk_key.pem and Google Drive
«Recovery-Kit/sabbaq/ops».
Usage: python scripts/decrypt_admin_apk.py <file.apk.cms> [...] --key <admin_apk_key.pem>
Writes <file.apk> beside each input. Exit 0 when every file opened, 1 otherwise, 2 on bad use.
"""
import os
import shutil
import subprocess
import sys
import zipfile


def main(argv):
    if "--key" not in argv or argv.index("--key") == len(argv) - 1:
        print(__doc__.strip().splitlines()[-2])
        return 2
    i = argv.index("--key")
    key, files = argv[i + 1], argv[:i] + argv[i + 2:]
    openssl = shutil.which("openssl")
    if not files or not openssl:
        print("needs one or more .apk.cms files and openssl on PATH")
        return 2
    failed = 0
    for f in files:
        out = f[:-4] if f.endswith(".cms") else f + ".apk"
        run = subprocess.run([openssl, "cms", "-decrypt", "-binary", "-inform", "DER", "-in", f, "-inkey", key, "-out", out],
                             capture_output=True, text=True)
        # An APK is a zip: a wrong key or a damaged download never passes for the app.
        if run.returncode != 0 or not zipfile.is_zipfile(out):
            print("%s: not opened (%s)" % (f, (run.stderr.strip().splitlines() or ["not an APK"])[-1]))
            if os.path.exists(out):
                os.remove(out)
            failed += 1
        else:
            print("%s -> %s" % (f, out))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
