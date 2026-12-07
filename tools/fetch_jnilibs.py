"""在本机（Windows）取 Termux 的 proot / loader / termux-exec，放进 jniLibs。

用途：让「快迭代 APK」不必每次走 300 MB 的 assets 通道——只要换壳和 proot 二进制，
手机上已有的 rootfs 解压结果可以继续用。

产物：
  app/src/main/jniLibs/arm64-v8a/libproot.so
  app/src/main/jniLibs/arm64-v8a/libprootloader.so
  app/src/main/jniLibs/arm64-v8a/libtermuxexec.so
"""
import io
import os
import sys
import tarfile
import urllib.request

REPO = "https://packages.termux.dev/apt/termux-main"
DEBS = {
    "proot": "pool/main/p/proot/proot_5.1.107.104_aarch64.deb",
    "termux-exec": "pool/main/t/termux-exec/termux-exec_1%3A2.5.0-1_aarch64.deb",
}
PROXY = "http://127.0.0.1:7897"
DEST = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                    "app", "src", "main", "jniLibs", "arm64-v8a")


def fetch(url):
    op = urllib.request.build_opener(
        urllib.request.ProxyHandler({"http": PROXY, "https": PROXY})
    )
    return op.open(urllib.request.Request(url, headers={"User-Agent": "dsh"}), timeout=180).read()


def ar_members(data):
    assert data.startswith(b"!<arch>\n")
    pos = 8
    while pos + 60 <= len(data):
        h = data[pos:pos + 60]
        name = h[0:16].decode("ascii", "replace").strip().rstrip("/")
        size = int(h[48:58].decode("ascii").strip())
        yield name, data[pos + 60: pos + 60 + size]
        pos += 60 + size + (size % 2)


def data_tar(deb_bytes):
    for name, body in ar_members(deb_bytes):
        if name.startswith("data.tar"):
            mode = "r:xz" if name.endswith(".xz") else "r:gz"
            return tarfile.open(fileobj=io.BytesIO(body), mode=mode)
    raise RuntimeError("没有 data.tar")


def extract_member(tar, suffix, out_path):
    """按路径后缀取出第一个普通文件（deb 里的路径形如 ./data/data/com.termux/files/usr/...）。"""
    for m in tar.getmembers():
        if m.name.endswith(suffix) and m.isfile():
            src = tar.extractfile(m).read()
            with open(out_path, "wb") as f:
                f.write(src)
            return len(src), m.name
    return None, None


def main():
    os.makedirs(DEST, exist_ok=True)

    print("下载 proot…")
    tar = data_tar(fetch(f"{REPO}/{DEBS['proot']}"))
    size, name = extract_member(tar, "bin/proot", os.path.join(DEST, "libproot.so"))
    print(f"  libproot.so <- {name} ({size} B)")
    size, name = extract_member(tar, "proot/loader", os.path.join(DEST, "libprootloader.so"))
    print(f"  libprootloader.so <- {name} ({size} B)")

    print("下载 termux-exec…")
    tar2 = data_tar(fetch(f"{REPO}/{DEBS['termux-exec']}"))
    size, name = extract_member(tar2, "libtermux-exec-ld-preload.so",
                               os.path.join(DEST, "libtermuxexec.so"))
    if size:
        print(f"  libtermuxexec.so <- {name} ({size} B)")
    else:
        print("  未取到 termux-exec 的 so（可选，不影响主路径）")

    print("\n产物：")
    for f in sorted(os.listdir(DEST)):
        p = os.path.join(DEST, f)
        print(f"  {f:<24} {os.path.getsize(p)} B")


if __name__ == "__main__":
    main()
