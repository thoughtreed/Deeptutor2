"""独立校验 CI 产出的单 APK：结构、assets、native libs、rootfs 校验和。"""
import hashlib
import sys
import zipfile

apk = sys.argv[1] if len(sys.argv) > 1 else r"C:\Users\Administrator\ci-out\dist\DeepTutor-Mobile-v1.1.0.apk"
expected_sha = sys.argv[2] if len(sys.argv) > 2 else r"C:\Users\Administrator\ci-out\out\rootfs.sha256"

print("apk:", apk)
import os
print("size: %.1f MB (%d bytes)" % (os.path.getsize(apk) / 1024 / 1024, os.path.getsize(apk)))

with zipfile.ZipFile(apk) as z:
    names = z.namelist()
    print("entries:", len(names))
    bad = z.testzip()
    print("zip integrity:", "OK" if bad is None else f"BAD({bad})")

    must = {
        "AndroidManifest.xml": None,
        "classes.dex": None,
        "resources.arsc": None,
        "assets/rootfs.tar.gz": None,
        "assets/rootfs.sha256": None,
        "lib/arm64-v8a/libproot.so": None,
        "lib/arm64-v8a/libprootloader.so": None,
    }
    print("\n关键条目：")
    for k in must:
        hit = [n for n in names if n == k]
        size = z.getinfo(hit[0]).file_size if hit else -1
        flag = "OK " if hit else "缺失"
        print(f"  [{flag}] {k:<34} {size if size >= 0 else ''}")

    libs = [n for n in names if n.startswith("lib/")]
    print("\nnative libs:", libs if libs else "（无）")

    dex = z.read("classes.dex")
    print("classes.dex magic:", dex[:8])

    # rootfs 校验和 vs 实际内容
    if "assets/rootfs.sha256" in names:
        want = z.read("assets/rootfs.sha256").decode().strip()
        h = hashlib.sha256()
        with z.open("assets/rootfs.tar.gz") as f:
            while True:
                chunk = f.read(1 << 20)
                if not chunk:
                    break
                h.update(chunk)
        got = h.hexdigest()
        print("\nrootfs sha256 期望:", want)
        print("rootfs sha256 实际:", got)
        print("一致:", want == got)
        if os.path.exists(expected_sha):
            file_want = open(expected_sha, encoding="utf-8").read().strip()
            print("artifact 里的 sha256 文件:", file_want, "-> 与包内一致:", file_want == want)
