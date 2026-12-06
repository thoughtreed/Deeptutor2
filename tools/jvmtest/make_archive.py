import io
import os
import sys
import tarfile
import time

out = sys.argv[1] if len(sys.argv) > 1 else r"C:\Users\Administrator\tartest\rootfs.tar.gz"
base = "rootfs"

# 长路径：触发 GNU 长文件名 / pax 扩展头
long_dir = base + "/usr/share/" + "/".join(["verylongdirectorysegment%02d" % i for i in range(4)])
long_name = long_dir + "/" + ("x" * 90) + ".txt"

entries = [
    (base + "/etc/os-release", b'PRETTY_NAME="Debian GNU/Linux 12 (bookworm)"\n', 0o644),
    (base + "/usr/bin/python3", b"#!/bin/sh\necho fake-python\n", 0o755),
    (base + "/usr/lib/ld-linux-aarch64.so.1", b"\x7fELF" + b"\0" * 60, 0o755),
    (base + "/root/.bashrc", b"export PS1='# '\n", 0o644),
    (base + "/opt/deeptutor/start.sh", b"#!/bin/bash\nexec deeptutor start --no-browser\n", 0o755),
    (base + "/中文目录/说明.txt", "中文内容测试\n".encode("utf-8"), 0o644),
    (long_name, b"long path payload\n", 0o644),
]

os.makedirs(os.path.dirname(out), exist_ok=True)
with tarfile.open(out, "w:gz") as tar:
    def add_dir(name, mode=0o755):
        info = tarfile.TarInfo(name)
        info.type = tarfile.DIRTYPE
        info.mode = mode
        info.mtime = int(time.time())
        tar.addfile(info)

    add_dir(base)
    add_dir(base + "/etc")
    add_dir(base + "/usr")
    add_dir(base + "/usr/bin")
    add_dir(base + "/usr/lib")
    add_dir(base + "/root")
    add_dir(base + "/opt")
    add_dir(base + "/opt/deeptutor")
    add_dir(base + "/中文目录")
    add_dir(long_dir)

    for name, payload, mode in entries:
        info = tarfile.TarInfo(name)
        info.size = len(payload)
        info.mode = mode
        info.mtime = int(time.time())
        tar.addfile(info, io.BytesIO(payload))

    # 相对符号链接（Debian rootfs 的典型形态）
    link = tarfile.TarInfo(base + "/usr/lib/libfake.so.1")
    link.type = tarfile.SYMTYPE
    link.linkname = "ld-linux-aarch64.so.1"
    link.mode = 0o777
    tar.addfile(link)

    # 绝对符号链接
    link2 = tarfile.TarInfo(base + "/lib64")
    link2.type = tarfile.SYMTYPE
    link2.linkname = "/usr/lib"
    link2.mode = 0o777
    tar.addfile(link2)

    # 硬链接
    hard = tarfile.TarInfo(base + "/usr/bin/python3.11")
    hard.type = tarfile.LNKTYPE
    hard.linkname = base + "/usr/bin/python3"
    hard.mode = 0o755
    tar.addfile(hard)

print("archive written:", out, os.path.getsize(out), "bytes")
print("long path length:", len(long_name))
