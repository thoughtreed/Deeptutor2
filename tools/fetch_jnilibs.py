"""取 Termux 的 proot / loader / termux-exec / libtalloc / libandroid-shmem → jniLibs。

关键：libproot.so 是动态链接的，DT_NEEDED 里要 `libtalloc.so.2` 和
`libandroid-shmem.so`。Android 只保证把 `lib*.so` 解到 nativeLibraryDir，
所以：
  * libtalloc.so.2 以 `libtalloc.so` 的名字打包（确保被解压）
  * 运行时再建软链 libtalloc.so.2 -> nativeLibraryDir/libtalloc.so，并设 LD_LIBRARY_PATH
"""
import io
import os
import re
import tarfile
import urllib.request

REPO = "https://packages.termux.dev/apt/termux-main"
INDEX_URL = f"{REPO}/dists/stable/main/binary-aarch64/Packages"
PROXY = "http://127.0.0.1:7897"
DEST = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                    "app", "src", "main", "jniLibs", "arm64-v8a")

# 目标：jniLibs 里的文件名 -> (包名, deb 内路径后缀)
WANTED = {
    "libproot.so":         ("proot",            "/bin/proot"),
    "libprootloader.so":   ("proot",            "/libexec/proot/loader"),
    "libtermuxexec.so":    ("termux-exec",      "/lib/libtermux-exec-ld-preload.so"),
    "libtalloc.so":        ("libtalloc",        "/lib/libtalloc.so.2"),
    "libandroid-shmem.so": ("libandroid-shmem", "/lib/libandroid-shmem.so"),
}


def http(url):
    op = urllib.request.build_opener(
        urllib.request.ProxyHandler({"http": PROXY, "https": PROXY})
    )
    return op.open(urllib.request.Request(url, headers={"User-Agent": "dsh"}), timeout=180).read()


def package_paths():
    """解析 Packages 索引，返回 {包名: deb 相对路径}。"""
    text = http(INDEX_URL).decode("utf-8", "replace")
    out = {}
    for block in text.split("\n\n"):
        name = re.search(r"^Package:\s*(\S+)", block, re.M)
        fn = re.search(r"^Filename:\s*(\S+)", block, re.M)
        if name and fn:
            out.setdefault(name.group(1), fn.group(1))
    return out


def ar_members(data):
    assert data.startswith(b"!<arch>\n")
    pos = 8
    while pos + 60 <= len(data):
        h = data[pos:pos + 60]
        name = h[0:16].decode("ascii", "replace").strip().rstrip("/")
        size = int(h[48:58].decode("ascii").strip())
        yield name, data[pos + 60: pos + 60 + size]
        pos += 60 + size + (size % 2)


def data_tar(deb):
    for name, body in ar_members(deb):
        if name.startswith("data.tar"):
            mode = "r:xz" if name.endswith(".xz") else "r:gz"
            return tarfile.open(fileobj=io.BytesIO(body), mode=mode)
    raise RuntimeError("deb 里没有 data.tar")


def take(tar, suffix, out_path):
    """先精确匹配路径后缀；找不到再按 basename 前缀匹配。

    Debian/Termux 惯例是 libfoo.so.2 做软链、真实文件叫 libfoo.so.2.5.0，
    所以只精确匹配会漏。
    """
    members = [m for m in tar.getmembers() if m.isfile()]
    hit = next((m for m in members if m.name.endswith(suffix)), None)
    if hit is None:
        base = os.path.basename(suffix)
        hit = next((m for m in members
                    if os.path.basename(m.name).startswith(base + ".")), None)
    if hit is None:
        return None, None
    with open(out_path, "wb") as f:
        f.write(tar.extractfile(hit).read())
    return os.path.getsize(out_path), hit.name


def main():
    os.makedirs(DEST, exist_ok=True)
    paths = package_paths()
    cache = {}

    for target, (pkg, suffix) in WANTED.items():
        if pkg not in paths:
            print(f"!! 索引里找不到包 {pkg}")
            continue
        if pkg not in cache:
            print(f"下载 {pkg} …")
            cache[pkg] = data_tar(http(f"{REPO}/{paths[pkg]}"))
        size, member = take(cache[pkg], suffix, os.path.join(DEST, target))
        if size:
            print(f"  {target:<22} <- {member}  ({size} B)")
        else:
            print(f"  {target:<22} !! 包里没找到 {suffix}")

    print("\njniLibs 内容：")
    for f in sorted(os.listdir(DEST)):
        print(f"  {f:<24} {os.path.getsize(os.path.join(DEST, f))} B")


if __name__ == "__main__":
    main()
