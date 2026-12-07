"""在本机解包 Termux 的 .deb，确认 proot / termux-exec 里的真实路径。

.deb 是 ar 归档，内含 data.tar.{xz,gz,zst}。用标准库解析，不依赖 dpkg。
"""
import io
import sys
import tarfile
import urllib.request

REPO = "https://packages.termux.dev/apt/termux-main"
PKGS = {
    "proot": "pool/main/p/proot/proot_5.1.107.104_aarch64.deb",
    "termux-exec": "pool/main/t/termux-exec/termux-exec_1%3A2.5.0-1_aarch64.deb",
}

PROXY = "http://127.0.0.1:7897"


def fetch(url: str) -> bytes:
    op = urllib.request.build_opener(
        urllib.request.ProxyHandler({"http": PROXY, "https": PROXY})
    )
    req = urllib.request.Request(url, headers={"User-Agent": "dsh-verify"})
    return op.open(req, timeout=120).read()


def ar_members(data: bytes):
    assert data.startswith(b"!<arch>\n"), "不是 ar 归档"
    pos = 8
    while pos + 60 <= len(data):
        header = data[pos:pos + 60]
        name = header[0:16].decode("ascii", "replace").strip().rstrip("/")
        size = int(header[48:58].decode("ascii").strip())
        body = data[pos + 60: pos + 60 + size]
        yield name, body
        pos += 60 + size + (size % 2)


def main():
    for pkg, path in PKGS.items():
        url = f"{REPO}/{path}"
        print(f"\n=== {pkg} ===")
        print("url:", url)
        try:
            data = fetch(url)
        except Exception as e:
            print("下载失败:", e)
            continue
        print("size:", len(data), "bytes")
        data_member = None
        for name, body in ar_members(data):
            print("  member:", name, len(body), "bytes")
            if name.startswith("data.tar"):
                data_member = (name, body)
        if not data_member:
            print("  !! 没有 data.tar")
            continue
        name, body = data_member
        mode = "r:xz" if name.endswith(".xz") else "r:gz" if name.endswith(".gz") else None
        if mode is None:
            print("  !! 不支持的压缩:", name)
            continue
        with tarfile.open(fileobj=io.BytesIO(body), mode=mode) as tar:
            members = [m for m in tar.getmembers() if m.isfile() or m.issym()]
            interesting = [m for m in members
                           if m.name.endswith(("bin/proot", "loader", ".so", ".so.1"))
                           or "/libexec/" in m.name]
            print(f"  文件总数: {len(members)}，关键条目 {len(interesting)} 个：")
            for m in interesting[:25]:
                kind = "symlink->" + str(tar.getmember(m.name).linkname) if m.issym() else "file"
                print(f"    {m.name}  ({m.size} B, mode {oct(m.mode)}, {kind})")


if __name__ == "__main__":
    main()
