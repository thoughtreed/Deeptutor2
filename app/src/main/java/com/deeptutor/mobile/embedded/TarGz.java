package com.deeptutor.mobile.embedded;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/**
 * 极简 tar (+gzip) 解包器。
 *
 * Android 框架没有 tar API，而 Debian 根文件系统里有大量符号链接（/lib64/ld-linux-aarch64.so.1、
 * usrmerge 的 /bin → usr/bin 等）。用 zip 装 rootfs 会丢符号链接，所以必须自己解析 tar。
 *
 * 支持：
 *   - 普通文件 '0' / NUL（含 ustar prefix 字段拼路径）
 *   - 目录 '5'
 *   - 符号链接 '2'
 *   - 硬链接 '1'（退化为复制）
 *   - GNU 长文件名 'L' / 长链接名 'K'
 *   - pax 扩展头 'x' 里的 path / linkpath / size
 *   - 跳过设备节点、FIFO 等无法在无 root 环境创建的类型
 *
 * 不做：稀疏文件、多卷归档（Debian rootfs 用不到）。
 *
 * 该类不依赖 Android API，可以在桌面 JVM 上直接测试。
 */
public final class TarGz {

    public interface Progress {
        void onProgress(long bytesDone, long bytesTotal, String currentName);
    }

    private static final int BLOCK = 512;

    private TarGz() {
    }

    /**
     * @param in        gzip 压缩的 tar 流（调用方负责关闭）
     * @param destDir   解包目标目录（必须已存在）
     * @param totalSize 归档解压后的大致字节数，仅用于进度显示，可传 0
     */
    public static void extract(InputStream in, File destDir, long totalSize, Progress progress)
            throws IOException {
        Path root = destDir.getCanonicalFile().toPath();
        if (!Files.isDirectory(root)) {
            throw new IOException("目标目录不存在: " + root);
        }

        byte[] header = new byte[BLOCK];
        long done = 0;
        String pendingLongName = null;
        String pendingLongLink = null;
        String paxPath = null;
        String paxLink = null;

        while (true) {
            int read = readFully(in, header, BLOCK);
            if (read == 0) break;                    // 正常结束
            if (read < BLOCK) throw new IOException("tar 头被截断");

            if (isZeroBlock(header)) {
                // 归档结束（其后可能还有填充块，直接停）
                break;
            }

            String name = readString(header, 0, 100);
            String prefix = readString(header, 345, 155);
            long size = readOctal(header, 124, 12);
            char type = (char) (header[156] & 0xFF);
            String linkName = readString(header, 157, 100);
            long mode = readOctal(header, 100, 8);

            if (type == 'L') {                        // GNU long name
                pendingLongName = readPayloadString(in, size);
                done += size;
                continue;
            }
            if (type == 'K') {                        // GNU long link name
                pendingLongLink = readPayloadString(in, size);
                done += size;
                continue;
            }
            if (type == 'x' || type == 'X' || type == 'g') {   // pax 扩展头
                String pax = readPayloadString(in, size);
                done += size;
                if (type != 'g') {
                    paxPath = paxValue(pax, "path");
                    paxLink = paxValue(pax, "linkpath");
                    String paxSize = paxValue(pax, "size");
                    if (paxSize != null) {
                        try {
                            size = Long.parseLong(paxSize.trim());
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
                continue;
            }

            String finalName = paxPath != null ? paxPath
                    : pendingLongName != null ? pendingLongName
                    : (!prefix.isEmpty() ? prefix + "/" + name : name);
            String finalLink = paxLink != null ? paxLink
                    : pendingLongLink != null ? pendingLongLink : linkName;
            pendingLongName = null;
            pendingLongLink = null;
            paxPath = null;
            paxLink = null;

            if (finalName.isEmpty()) {
                skip(in, size);
                done += size;
                continue;
            }

            Path target = safeResolve(root, finalName);
            File targetFile = target.toFile();

            switch (type) {
                case '5': {                            // 目录
                    Files.createDirectories(target);
                    applyMode(targetFile, mode);
                    break;
                }
                case '2': {                            // 符号链接
                    Files.createDirectories(target.getParent());
                    deleteIfExists(target);
                    try {
                        Files.createSymbolicLink(target, Path.of(finalLink));
                    } catch (IOException | UnsupportedOperationException e) {
                        // 某些文件系统不支持符号链接；退化为写一个普通文件记录目标
                        Files.write(target, ("SYMLINK->" + finalLink).getBytes(StandardCharsets.UTF_8));
                    }
                    break;
                }
                case '1': {                            // 硬链接：退化为复制
                    Path source = safeResolve(root, finalLink);
                    Files.createDirectories(target.getParent());
                    deleteIfExists(target);
                    Files.copy(source, target);
                    break;
                }
                case '0':
                case 0:
                case '7': {                            // 普通文件
                    Files.createDirectories(target.getParent());
                    deleteIfExists(target);
                    try (OutputStream out = new FileOutputStream(targetFile)) {
                        copyExactly(in, out, size);
                    }
                    applyMode(targetFile, mode);
                    break;
                }
                default: {
                    // 设备节点 / FIFO 等：无 root 环境创建不了，跳过数据
                    skip(in, size);
                    break;
                }
            }

            done += size;
            // 每个条目后按 512 对齐补齐（普通文件已读完正文字节）
            if (type != '5' && type != '2' && type != '1') {
                long pad = (BLOCK - (size % BLOCK)) % BLOCK;
                if (pad > 0) skip(in, pad);
                done += pad;
            }

            if (progress != null) {
                progress.onProgress(done, totalSize, finalName);
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private static Path safeResolve(Path root, String name) throws IOException {
        String cleaned = name;
        while (cleaned.startsWith("./")) cleaned = cleaned.substring(2);
        while (cleaned.startsWith("/")) cleaned = cleaned.substring(1);
        Path resolved = root.resolve(cleaned).normalize();
        if (!resolved.startsWith(root)) {
            throw new IOException("tar 条目越界: " + name);
        }
        return resolved;
    }

    private static void deleteIfExists(Path p) throws IOException {
        try {
            Files.deleteIfExists(p);
        } catch (IOException e) {
            // 目录非空时也强删，避免重复解包失败
            Files.walk(p)
                    .sorted((a, b) -> b.getNameCount() - a.getNameCount())
                    .forEach(x -> {
                        try {
                            Files.deleteIfExists(x);
                        } catch (IOException ignored) {
                        }
                    });
        }
    }

    private static void applyMode(File f, long mode) {
        if (mode <= 0) return;
        boolean ownerExec = (mode & 0100) != 0;
        f.setExecutable(ownerExec, false);
        f.setReadable(true, false);
        boolean ownerWrite = (mode & 0200) != 0;
        f.setWritable(ownerWrite, false);
    }

    private static int readFully(InputStream in, byte[] buf, int len) throws IOException {
        int total = 0;
        while (total < len) {
            int n = in.read(buf, total, len - total);
            if (n < 0) break;
            total += n;
        }
        return total;
    }

    private static boolean isZeroBlock(byte[] block) {
        for (byte b : block) {
            if (b != 0) return false;
        }
        return true;
    }

    private static String readString(byte[] buf, int off, int len) {
        int end = off;
        int limit = off + len;
        while (end < limit && buf[end] != 0) end++;
        return new String(buf, off, end - off, StandardCharsets.UTF_8).trim();
    }

    private static long readOctal(byte[] buf, int off, int len) {
        // 有的实现用 base-256（首字节最高位为 1），这里兼容处理
        if ((buf[off] & 0x80) != 0) {
            long value = buf[off] & 0x7F;
            for (int i = 1; i < len; i++) {
                value = (value << 8) | (buf[off + i] & 0xFF);
            }
            return value;
        }
        String s = readString(buf, off, len);
        if (s.isEmpty()) return 0;
        try {
            return Long.parseLong(s, 8);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String readPayloadString(InputStream in, long size) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        copyExactly(in, out, size);
        long pad = (BLOCK - (size % BLOCK)) % BLOCK;
        if (pad > 0) skip(in, pad);
        String s = out.toString("UTF-8");
        int nul = s.indexOf('\0');
        return nul >= 0 ? s.substring(0, nul) : s;
    }

    private static String paxValue(String pax, String key) {
        // 格式： "<len> key=value\n"
        String[] lines = pax.split("\n");
        for (String line : lines) {
            int sp = line.indexOf(' ');
            if (sp <= 0) continue;
            String kv = line.substring(sp + 1);
            int eq = kv.indexOf('=');
            if (eq <= 0) continue;
            if (kv.substring(0, eq).equals(key)) {
                return kv.substring(eq + 1);
            }
        }
        return null;
    }

    private static void copyExactly(InputStream in, OutputStream out, long size) throws IOException {
        byte[] buf = new byte[65536];
        long remaining = size;
        while (remaining > 0) {
            int want = (int) Math.min(buf.length, remaining);
            int n = in.read(buf, 0, want);
            if (n < 0) throw new IOException("tar 正文被截断");
            out.write(buf, 0, n);
            remaining -= n;
        }
    }

    private static void skip(InputStream in, long size) throws IOException {
        byte[] buf = new byte[8192];
        long remaining = size;
        while (remaining > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, remaining));
            if (n < 0) break;
            remaining -= n;
        }
    }

    /** 供测试使用：判断某路径是否是符号链接（避免引入 android 依赖）。 */
    static boolean isSymlink(Path p) {
        return Files.isSymbolicLink(p);
    }

    /** 供测试使用：读取符号链接目标。 */
    static Path symlinkTarget(Path p) throws IOException {
        return Files.readSymbolicLink(p);
    }

    static boolean exists(Path p) {
        return Files.exists(p, LinkOption.NOFOLLOW_LINKS);
    }
}
