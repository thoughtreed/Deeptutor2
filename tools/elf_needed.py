"""直接解析 ELF 的 DT_NEEDED，列出 proot / loader 到底依赖哪些共享库。

不依赖 readelf / ldd（Windows 上没有），纯标准库实现，够用即可。
"""
import os
import struct
import sys

DT_NEEDED = 1
DT_STRTAB = 5
PT_LOAD = 1
PT_DYNAMIC = 2
SHT_DYNAMIC = 6


def parse_elf(path):
    with open(path, "rb") as f:
        data = f.read()
    if data[:4] != b"\x7fELF":
        raise SystemExit(f"{path} 不是 ELF")
    ei_class = data[4]      # 2 = 64-bit
    ei_data = data[5]       # 1 = little endian
    assert ei_class == 2 and ei_data == 1, "只处理 64 位小端"

    e_phoff = struct.unpack_from("<Q", data, 0x20)[0]
    e_phentsize = struct.unpack_from("<H", data, 0x36)[0]
    e_phnum = struct.unpack_from("<H", data, 0x38)[0]

    loads, dynamic = [], None
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        p_type = struct.unpack_from("<I", data, off)[0]
        p_offset = struct.unpack_from("<Q", data, off + 0x08)[0]
        p_vaddr = struct.unpack_from("<Q", data, off + 0x10)[0]
        p_filesz = struct.unpack_from("<Q", data, off + 0x20)[0]
        if p_type == PT_LOAD:
            loads.append((p_vaddr, p_offset, p_filesz))
        elif p_type == PT_DYNAMIC:
            dynamic = (p_offset, p_filesz)

    if not dynamic:
        return [], "无 PT_DYNAMIC（可能是静态链接）"

    def vaddr_to_off(vaddr):
        for v, o, sz in loads:
            if v <= vaddr < v + sz:
                return o + (vaddr - v)
        raise ValueError("vaddr 不在任何 PT_LOAD 内")

    dyn_off, dyn_sz = dynamic
    entries = []
    for pos in range(0, dyn_sz, 16):
        tag = struct.unpack_from("<q", data, dyn_off + pos)[0]
        val = struct.unpack_from("<Q", data, dyn_off + pos + 8)[0]
        if tag == 0:
            break
        entries.append((tag, val))

    strtab_vaddr = next((v for t, v in entries if t == DT_STRTAB), None)
    if strtab_vaddr is None:
        return [], "没有 DT_STRTAB"
    strtab_off = vaddr_to_off(strtab_vaddr)

    needed = []
    for t, v in entries:
        if t == DT_NEEDED:
            off = strtab_off + v
            end = data.index(b"\x00", off)
            needed.append(data[off:end].decode("utf-8", "replace"))
    return needed, "动态链接"


def main():
    base = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                        "app", "src", "main", "jniLibs", "arm64-v8a")
    for name in sorted(os.listdir(base)):
        p = os.path.join(base, name)
        if not os.path.isfile(p):
            continue
        try:
            needed, kind = parse_elf(p)
        except Exception as e:
            print(f"{name}: 解析失败 {e}")
            continue
        print(f"\n{name}  ({kind})")
        for n in needed:
            print(f"   DT_NEEDED  {n}")
        if not needed:
            print("   （无外部依赖）")


if __name__ == "__main__":
    main()
