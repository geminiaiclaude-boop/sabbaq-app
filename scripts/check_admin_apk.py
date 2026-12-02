"""Opens a built administration APK and fails if its merged manifest ships what the administration app must not
(audit 05 I-04): the push library's components and permissions it removes (no push token is registered there), any
Firebase or data-transport component, the drivers' services (accessibility, keeper, floating control, notification
listener, update), the permissions only those need, or the map library's Vulkan requirement (an optional page here).
admin/src/main/AndroidManifest.xml says what is removed; this proves the artefact, since only the build merges the
libraries' manifests.

The manifest inside an APK is Android's binary XML; it is read here with no tool and no library.
Usage: python scripts/check_admin_apk.py <admin.apk> [...]. Exit 0 when clean, 1 with every hit printed.
"""
import struct
import sys
import zipfile

ANDROID_NAME = 0x01010003
ANDROID_REQUIRED = 0x0101028E
NO_INDEX = 0xFFFFFFFF

PACKAGE = "app.sabbaq.admin"
COMPONENTS = {"activity", "activity-alias", "service", "receiver", "provider"}
# Components no administration build may carry: the push library's, Firebase's and data-transport's, and the drivers'.
FORBIDDEN_COMPONENT_PREFIXES = (
    "com.google.firebase.", "com.google.android.datatransport.", "com.google.android.gms.measurement.",
    "app.sabbaq.service.", "app.sabbaq.fleet.", "app.sabbaq.driver.", "app.sabbaq.notifications.", "app.sabbaq.receiver.",
)
FORBIDDEN_PERMISSIONS = {
    "android.permission.WAKE_LOCK", "com.google.android.c2dm.permission.RECEIVE", "android.permission.ACCESS_WIFI_STATE",
    "android.permission.SYSTEM_ALERT_WINDOW", "android.permission.BIND_ACCESSIBILITY_SERVICE",
    "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE", "android.permission.REQUEST_INSTALL_PACKAGES",
    "android.permission.FOREGROUND_SERVICE", "android.permission.SCHEDULE_EXACT_ALARM", "android.permission.USE_EXACT_ALARM",
}
OPTIONAL_FEATURES = {"android.hardware.vulkan.version", "android.hardware.microphone"}


def _strings(data, at):
    """The string pool chunk at [at]: its strings in order."""
    _, header, _ = struct.unpack_from("<HHI", data, at)
    count, _, flags, start, _ = struct.unpack_from("<IIIII", data, at + 8)
    utf8 = bool(flags & 0x100)
    offsets = struct.unpack_from("<%dI" % count, data, at + header)
    out = []
    for off in offsets:
        p = at + start + off
        if utf8:
            # Two lengths, each one or two bytes: the UTF-16 length, then the byte length.
            for _ in range(2):
                n = data[p]; p += 1
                if n & 0x80:
                    n = ((n & 0x7F) << 8) | data[p]; p += 1
            out.append(data[p:p + n].decode("utf-8", "replace"))
        else:
            n = struct.unpack_from("<H", data, p)[0]; p += 2
            if n & 0x8000:
                n = ((n & 0x7FFF) << 16) | struct.unpack_from("<H", data, p)[0]; p += 2
            out.append(data[p:p + 2 * n].decode("utf-16-le", "replace"))
    return out


def elements(data):
    """Every element of a binary XML file as (tag, {attribute: value}); values are strings, booleans or ints."""
    if struct.unpack_from("<H", data, 0)[0] != 0x0003:
        raise ValueError("not a binary XML file")
    strings, res_ids, out = [], [], []
    at = struct.unpack_from("<H", data, 2)[0]
    while at + 8 <= len(data):
        kind, header, size = struct.unpack_from("<HHI", data, at)
        if size < 8:
            raise ValueError("broken chunk at %d" % at)
        if kind == 0x0001:
            strings = _strings(data, at)
        elif kind == 0x0180:
            res_ids = list(struct.unpack_from("<%dI" % ((size - header) // 4), data, at + header))
        elif kind == 0x0102:
            name_idx, attr_start, attr_size, attr_count = struct.unpack_from("<IHHH", data, at + header + 4)
            attrs = {}
            for i in range(attr_count):
                a = at + header + attr_start + i * attr_size
                _, aname, raw, _, _, dtype, value = struct.unpack_from("<IIIHBBI", data, a)
                key = strings[aname] if aname < len(strings) else ""
                # An attribute is known by its resource id when aapt kept no name for it.
                rid = res_ids[aname] if aname < len(res_ids) else None
                if rid == ANDROID_NAME:
                    key = "name"
                elif rid == ANDROID_REQUIRED:
                    key = "required"
                if raw != NO_INDEX and raw < len(strings):
                    attrs[key] = strings[raw]
                elif dtype == 0x03 and value < len(strings):
                    attrs[key] = strings[value]
                elif dtype == 0x12:
                    attrs[key] = value != 0
                else:
                    attrs[key] = value
            out.append((strings[name_idx] if name_idx < len(strings) else "", attrs))
        at += size
    return out


def problems(manifest_elements):
    hits = []
    package = next((a.get("package") for t, a in manifest_elements if t == "manifest"), None)
    # The debug build carries its own suffix (applicationIdSuffix ".debug").
    if package not in (PACKAGE, PACKAGE + ".debug"):
        hits.append("package %r, not %s" % (package, PACKAGE))
    for tag, attrs in manifest_elements:
        name = str(attrs.get("name", ""))
        if tag in COMPONENTS and name.startswith(FORBIDDEN_COMPONENT_PREFIXES):
            hits.append("%s %s" % (tag, name))
        if tag in ("uses-permission", "uses-permission-sdk-23") and name in FORBIDDEN_PERMISSIONS:
            hits.append("permission %s" % name)
        if tag == "uses-feature" and name in OPTIONAL_FEATURES and attrs.get("required", True) is not False:
            hits.append("feature %s required" % name)
    return hits


def check(apk):
    with zipfile.ZipFile(apk) as z:
        if "AndroidManifest.xml" not in z.namelist():
            return ["no AndroidManifest.xml in the APK"]
        found = elements(z.read("AndroidManifest.xml"))
    # The check means nothing on a manifest it could not read.
    if not any(t == "activity" for t, _ in found):
        return ["no activity read from the manifest: not checked"]
    return problems(found)


def main(paths):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    if not paths:
        print("usage: check_admin_apk.py <admin.apk> [...]")
        return 2
    status = 0
    for apk in paths:
        hits = check(apk)
        for h in hits:
            print("%s: %s" % (apk, h))
        print("%s: %s" % (apk, "CLEAN" if not hits else "%d hit(s)" % len(hits)))
        status |= 1 if hits else 0
    return status


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
