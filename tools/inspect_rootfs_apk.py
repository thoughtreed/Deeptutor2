"""检查 CI 产出的 single APK 里 assets/rootfs.tar.gz 的关键结构。

重点关注 Debian usrmerge 的软链（/lib -> usr/lib）与 arm64 动态解释器，
因为 proot 报 execve ENOENT 通常就是这两处之一不对。
"""
import sys
import tarfile
import zipfile

apk = sys.argv[1] if len(sys.argv) > 1 else r"C:\Users\Administrator\ci-out4\dist\DeepTutor-Mobile-v1.1.2.apk"

WANT = [
    "./bin", "./lib", "./lib64", "./sbin",
    "./usr/bin/env", "./bin/bash",
    "./lib/ld-linux-aarch64.so.1",
    "./usr/lib/aarch64-linux-gnu/ld-linux-aarch64.so.1",
    "./opt/deeptutor/start.sh",
    "./opt/node/bin/node",
    "./opt/deeptutor/bin/deeptutor",
]

found = {}

with zipfile.ZipFile(apk) as z:
    name = "assets/rootfs.tar.gz"
    if name not in z.namelist():
        print("APK 里没有", name)
        sys.exit(1)
    with z.open(name) as raw:
        with tarfile.open(fileobj=raw, mode="r|gz") as tar:
            count = 0
            for m in tar:
                count += 1
                n = m.name
                if n in WANT and n not in found:
                    kind = "dir" if m.isdir() else "symlink->" + m.linkname if m.issym() else \
                           "file" if m.isfile() else "other"
                    found[n] = (kind, m.size, oct(m.mode))
                # lib64 可能叫 ./lib64，也可能不存在；顺带记录任何 ld-linux*
                if "ld-linux" in n and n not in found:
                    found[n] = ("file" if m.isfile() else "symlink->" + m.linkname,
                                m.size, oct(m.mode))
                if len(found) >= len(WANT) + 2:
                    # 已经收齐，继续读完以保持流完整即可（这里直接停）
                    break
            print(f"已扫描 {count} 个条目")

print("\n关键路径检查：")
for w in WANT:
    if w in found:
        kind, size, mode = found[w]
        print(f"  [OK ] {w:<44} {kind:<6} {size:>9} B  mode={mode}")
    else:
        print(f"  [缺失] {w}")
