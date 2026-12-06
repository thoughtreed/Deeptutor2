package com.deeptutor.mobile;

import android.net.Uri;

import java.net.URI;

/**
 * 服务地址的规范化与校验。
 *
 * 用户往往直接粘贴 “192.168.1.10:3782” 或 “http://pc.local:3782/”，
 * 这里统一补全 scheme、去掉多余路径尾斜杠，并拒绝明显非法的输入。
 */
final class ServerProfile {

    /** 规范化后的地址；非法输入返回 null。 */
    static String normalize(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        // 去掉用户可能带上的引号/空白
        s = s.replace(" ", "").replace("\n", "").replace("\r", "");
        if (s.startsWith("\"") && s.endsWith("\"") && s.length() > 2) {
            s = s.substring(1, s.length() - 1);
        }
        String lower = s.toLowerCase();
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            // 用户省略了协议：优先 http（局域网自建服务的默认形态）
            s = "http://" + s;
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        try {
            URI uri = new URI(s);
            String scheme = uri.getScheme();
            if (scheme == null) return null;
            scheme = scheme.toLowerCase();
            if (!scheme.equals("http") && !scheme.equals("https")) return null;
            String host = uri.getHost();
            if (host == null || host.isEmpty()) return null;
            if (host.contains(" ")) return null;
            int port = uri.getPort();
            if (port != -1 && (port < 1 || port > 65535)) return null;
            String path = uri.getPath();
            if (path == null) path = "";
            StringBuilder sb = new StringBuilder();
            sb.append(scheme).append("://").append(host);
            if (port != -1) sb.append(':').append(port);
            if (!path.isEmpty() && !path.equals("/")) sb.append(path);
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** 判断地址是否指向“手机自己”，用于给出更有用的提示。 */
    static boolean isLoopback(String normalizedUrl) {
        try {
            String host = new URI(normalizedUrl).getHost();
            if (host == null) return false;
            host = host.toLowerCase();
            return host.equals("localhost")
                    || host.equals("127.0.0.1")
                    || host.equals("::1")
                    || host.equals("[::1]");
        } catch (Exception e) {
            return false;
        }
    }

    /** 从 content-disposition 或 URL 推断一个可用作文件名的字符串。 */
    static String guessFileName(String contentDisposition, String url, String mimeType) {
        String name = null;
        if (contentDisposition != null) {
            String[] parts = contentDisposition.split(";");
            for (String part : parts) {
                String p = part.trim();
                String lp = p.toLowerCase();
                if (lp.startsWith("filename*=")) {
                    // RFC 5987: filename*=UTF-8''%E4%BD%A0.md
                    int idx = p.indexOf("''");
                    if (idx > 0) {
                        try {
                            name = Uri.decode(p.substring(idx + 2));
                        } catch (Exception ignored) {
                        }
                    }
                } else if (lp.startsWith("filename=")) {
                    String v = p.substring("filename=".length()).trim();
                    if (v.startsWith("\"") && v.endsWith("\"") && v.length() > 1) {
                        v = v.substring(1, v.length() - 1);
                    }
                    if (name == null) name = v;
                }
            }
        }
        if (name == null || name.trim().isEmpty()) {
            try {
                String path = Uri.parse(url).getLastPathSegment();
                if (path != null && !path.trim().isEmpty()) name = path;
            } catch (Exception ignored) {
            }
        }
        if (name == null || name.trim().isEmpty()) {
            String ext = "";
            if (mimeType != null) {
                if (mimeType.contains("markdown")) ext = ".md";
                else if (mimeType.contains("pdf")) ext = ".pdf";
                else if (mimeType.contains("json")) ext = ".json";
                else if (mimeType.contains("zip")) ext = ".zip";
                else if (mimeType.contains("plain")) ext = ".txt";
            }
            name = "deeptutor-" + System.currentTimeMillis() + ext;
        }
        // 只保留安全字符，避免路径穿越
        name = name.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_").trim();
        if (name.isEmpty()) name = "deeptutor-" + System.currentTimeMillis();
        if (name.length() > 120) {
            int dot = name.lastIndexOf('.');
            String ext = dot > 0 && name.length() - dot <= 8 ? name.substring(dot) : "";
            name = name.substring(0, Math.min(100, name.length())) + ext;
        }
        return name;
    }
}
