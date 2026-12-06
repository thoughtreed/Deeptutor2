package com.deeptutor.mobile.embedded;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * 桌面 JVM 上的 TarGz 验证程序（不打包进 APK）。
 * 用法: java com.deeptutor.mobile.embedded.TarGzTestMain <tar.gz> <目标目录>
 */
public final class TarGzTestMain {

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: TarGzTestMain <tar.gz> <destDir>");
            System.exit(2);
        }
        File archive = new File(args[0]);
        File dest = new File(args[1]);
        if (!dest.exists() && !dest.mkdirs()) {
            throw new IllegalStateException("cannot create dest " + dest);
        }

        long t0 = System.currentTimeMillis();
        long[] last = {0};
        try (InputStream raw = new FileInputStream(archive);
             InputStream gz = new GZIPInputStream(new BufferedInputStream(raw), 65536)) {
            TarGz.extract(gz, dest, archive.length() * 3, (done, total, name) -> {
                if (done - last[0] > 200000) {
                    last[0] = done;
                }
            });
        }
        long ms = System.currentTimeMillis() - t0;

        List<String> lines = new ArrayList<>();
        Path root = dest.toPath();
        try (var walk = Files.walk(root)) {
            walk.forEach(p -> {
                String rel = root.relativize(p).toString().replace('\\', '/');
                if (rel.isEmpty()) return;
                String kind;
                String extra = "";
                try {
                    if (Files.isSymbolicLink(p)) {
                        kind = "symlink";
                        extra = Files.readSymbolicLink(p).toString();
                    } else if (Files.isDirectory(p)) {
                        kind = "dir";
                    } else {
                        kind = "file";
                        extra = String.valueOf(Files.size(p));
                    }
                } catch (Exception e) {
                    kind = "error:" + e.getClass().getSimpleName();
                }
                lines.add(kind + "\t" + rel + "\t" + extra);
            });
        }
        lines.sort(String::compareTo);
        for (String l : lines) {
            System.out.println(l);
        }
        System.err.printf("extracted %d entries in %d ms%n", lines.size(), ms);
    }
}
