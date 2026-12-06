"""校验 NAS compose 文件的语法与关键约束（不需要 docker）。

用法:
    python tools/check_compose.py <compose 文件> [--allow-missing-healthcheck]
"""
import sys

import yaml

args = [a for a in sys.argv[1:] if not a.startswith("--")]
flags = {a for a in sys.argv[1:] if a.startswith("--")}
allow_no_hc = "--allow-missing-healthcheck" in flags

path = args[0] if args else r"C:\Users\Administrator\dt-android\deploy\nas\docker-compose.yml"
with open(path, encoding="utf-8") as f:
    doc = yaml.safe_load(f)

problems = []
svc = (doc.get("services") or {}).get("deeptutor")
if not svc:
    problems.append("缺少 services.deeptutor")

if svc:
    image = str(svc.get("image", ""))
    print("image:", image)
    if "@sha256" not in image and not image.split(":")[-1][0].isdigit():
        problems.append("image 未固定版本标签（应形如 ghcr.io/hkuds/deeptutor:1.7.5）")

    ports = svc.get("ports") or []
    print("ports:", ports)
    for p in ports:
        if not isinstance(p, str):
            problems.append(f"端口写法应为字符串: {p!r}")
    joined = " ".join(map(str, ports))
    if "3782:3782" not in joined:
        problems.append("必须发布 3782（Web 前端）供手机访问")
    if "8001:8001" in joined and "127.0.0.1:8001:8001" not in joined:
        problems.append("8001 被发布到了所有网卡（后端 API 不应对外暴露）")

    vols = svc.get("volumes") or []
    print("volumes:", vols)
    # 只要有一条挂载落在容器的 /app/data 即可（宿主机路径可以是相对的 ./appdata，
    # 也可以是绝对路径 /sata1/... —— 极空间/群晖用户必须用绝对路径）
    data_mounted = any(str(v).endswith(":/app/data") or ":/app/data:" in str(v) for v in vols)
    if not data_mounted:
        problems.append("缺少挂载到 /app/data 的数据卷（设置与知识库会丢）")
    for v in vols:
        host = str(v).split(":")[0]
        if host.startswith("//") or host.lower().startswith(("nfs", "cifs", "smb")):
            problems.append(f"数据卷指向网络共享，SQLite/向量索引会损坏: {v}")

    env = svc.get("environment") or {}
    print("environment keys:", sorted(env.keys()) if isinstance(env, dict) else env)
    if isinstance(env, dict):
        if "PUID" not in env or "PGID" not in env:
            problems.append("缺少 PUID/PGID（NAS 上会出现权限错误）")
        for k in ("PUID", "PGID"):
            if str(env.get(k)) in ("0", "root"):
                problems.append(f"{k} 不能是 0/root")

    hc = svc.get("healthcheck") or {}
    print("healthcheck:", hc.get("test"))
    if not hc.get("test") and not allow_no_hc:
        problems.append("缺少 healthcheck")

    print("restart:", svc.get("restart"))
    if svc.get("restart") != "unless-stopped":
        problems.append("restart 建议为 unless-stopped")

print()
if problems:
    print("FAIL:")
    for p in problems:
        print("  -", p)
    sys.exit(1)
print("compose OK：语法可解析，关键约束全部满足")
