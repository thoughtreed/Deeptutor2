"""独立校验 APK：ZIP 结构、classes.dex、v1(JAR) 摘要、APK Signing Block。

不依赖 apksigner 的结论，避免"工具说是就是"。

用法: python tools/verify_apk.py <apk 路径>
"""
import base64
import hashlib
import struct
import sys
import zipfile

path = sys.argv[1] if len(sys.argv) > 1 else r"C:\Users\Administrator\dt-android\dist\DeepTutor-Mobile-v1.0.0.apk"
print("file:", path)
data = open(path, "rb").read()
print("size:", len(data), "bytes")

# ------------------------------------------------------------------ ZIP 层
with zipfile.ZipFile(path) as z:
    names = z.namelist()
    print("entries:", len(names))
    print("zip integrity:", "OK" if z.testzip() is None else "BAD")

    if "classes.dex" in names:
        dex = z.read("classes.dex")
        print("classes.dex: present, magic=%r, size=%d" % (dex[:8], len(dex)))
    else:
        print("classes.dex: MISSING")

    meta = [n for n in names if n.startswith("META-INF/")]
    print("META-INF:", meta)

    # ------------------------------------------------- v1 (JAR) 摘要逐项核对
    mf_name = "META-INF/MANIFEST.MF"
    if mf_name in names:
        mf = z.read(mf_name).decode("utf-8", "replace")
        sections, cur = {}, None
        for line in mf.splitlines():
            if line.startswith("Name: "):
                cur = line[6:].strip()
                sections[cur] = {}
            elif cur and ": " in line:
                k, v = line.split(": ", 1)
                sections[cur][k.strip()] = v.strip()

        ok, problems = 0, []
        for name, attrs in sections.items():
            if "SHA-256-Digest" in attrs:
                alg, want = "sha256", attrs["SHA-256-Digest"]
            elif "SHA1-Digest" in attrs:
                alg, want = "sha1", attrs["SHA1-Digest"]
            else:
                problems.append((name, "no-digest"))
                continue
            try:
                got = base64.b64encode(hashlib.new(alg, z.read(name)).digest()).decode()
            except KeyError:
                problems.append((name, "entry-missing"))
                continue
            if got == want:
                ok += 1
            else:
                problems.append((name, "digest-mismatch"))
        print(f"v1 manifest sections: {len(sections)}, digest OK: {ok}")
        if problems:
            print("v1 problems (first 5):", problems[:5])

        sf_names = [n for n in names if n.startswith("META-INF/") and n.endswith(".SF")]
        if sf_names:
            sf = z.read(sf_names[0]).decode("utf-8", "replace")
            for line in sf.splitlines():
                if line.startswith("SHA-256-Digest-Manifest:"):
                    want = line.split(":", 1)[1].strip()
                    got = base64.b64encode(hashlib.sha256(mf.encode("utf-8")).digest()).decode()
                    print("v1 SF/MANIFEST digest match:", want == got)
    else:
        print("v1: no MANIFEST.MF")

# ------------------------------------------------------ APK Signing Block
magic = b"APK Sig Block 42"
idx = data.rfind(magic)
if idx <= 0:
    print("APK Signing Block: ABSENT")
    sys.exit(0)

print("APK Signing Block: magic at", idx)

# 块结构: [uint64 size][id-value pairs][uint64 size][magic]
# size 的定义是"块长度减去开头 8 字节的 size 字段"，因此 magic 起点的关系是
#   magic = start + size - 8   =>   start = magic + 8 - size
# apksigner 还会在块前补零做 4096 对齐，所以必须反解 start 而不能直接减。
block_start = None
for start in range(idx + 8 - (1 << 20), idx + 8):
    if start < 0 or start + 8 > len(data):
        continue
    size = struct.unpack("<Q", data[start:start + 8])[0]
    if 0 < size <= (1 << 20) and start + size == idx + 8:
        block_start = start
        break

if block_start is None:
    print("block parse: FAILED (no valid leading size field)")
    sys.exit(1)

size = struct.unpack("<Q", data[block_start:block_start + 8])[0]
print(f"block start: {block_start}, declared size: {size}")

ids, pos = [], block_start + 8
while pos < idx - 8:
    pair_len = struct.unpack("<Q", data[pos:pos + 8])[0]
    if pair_len < 4 or pos + 8 + pair_len > idx - 8:
        print("warning: malformed id-value pair at", pos)
        break
    ids.append(struct.unpack("<I", data[pos + 8:pos + 12])[0])
    pos += 8 + pair_len

print("signature pairs:", [hex(i) for i in ids])
print("has v2 (0x7109871a):", 0x7109871A in ids)
print("has v3 (0xf05368c0):", 0xF05368C0 in ids)
print("has v3.1 (0x1b93ad61):", 0x1B93AD61 in ids)
