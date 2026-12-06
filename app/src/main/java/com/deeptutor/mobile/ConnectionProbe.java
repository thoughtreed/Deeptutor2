package com.deeptutor.mobile;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.security.cert.X509Certificate;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * 连接自检。
 *
 * 目标不是“跑通一次 HTTP 请求”，而是让用户在两秒内知道该改哪里：
 * 地址写错、端口填成后端端口、服务没起、防火墙拦了、还是证书问题。
 *
 * 只在后台线程调用（内部使用阻塞 IO）。
 */
final class ConnectionProbe {

    static final int KIND_OK = 0;              // 命中 DeepTutor 前端/健康检查
    static final int KIND_NOT_DEEPTUTOR = 1;   // 能访问，但不像 DeepTutor
    static final int KIND_BACKEND_PORT = 2;    // 命中了后端 API 端口而不是前端
    static final int KIND_FAIL = 3;            // 完全没连上

    static final int ERR_NONE = 0;
    static final int ERR_DNS = 1;
    static final int ERR_TIMEOUT = 2;
    static final int ERR_REFUSED = 3;
    static final int ERR_SSL = 4;
    static final int ERR_OTHER = 5;

    static final class Result {
        final int kind;
        final int errorKind;
        final int httpStatus;
        final long elapsedMs;
        final String detail;

        Result(int kind, int errorKind, int httpStatus, long elapsedMs, String detail) {
            this.kind = kind;
            this.errorKind = errorKind;
            this.httpStatus = httpStatus;
            this.elapsedMs = elapsedMs;
            this.detail = detail;
        }
    }

    private ConnectionProbe() {
    }

    static Result probe(String baseUrl, boolean trustSelfSigned) {
        long start = System.currentTimeMillis();
        // 先打健康检查；DeepTutor 后端 /health/live 返回 {"status":"alive"}
        Result health = request(baseUrl + "/health/live", trustSelfSigned, start);
        if (health.kind == KIND_OK) {
            return health;
        }
        if (health.kind == KIND_FAIL && health.errorKind != ERR_NONE) {
            return health;
        }
        // 再退回首页判断（某些部署把 /health 放在别处或被反代拦截）
        return request(baseUrl, trustSelfSigned, start);
    }

    private static Result request(String url, boolean trustSelfSigned, long start) {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(url);
            conn = (HttpURLConnection) u.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("Accept", "text/html,application/json;q=0.9,*/*;q=0.8");
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("User-Agent", "DeepTutorAndroidProbe/1.0");
            if (trustSelfSigned && conn instanceof HttpsURLConnection) {
                applyTrustAll((HttpsURLConnection) conn);
            }
            int code = conn.getResponseCode();
            String body = readBody(conn, 64 * 1024);
            long elapsed = System.currentTimeMillis() - start;

            String lower = body == null ? "" : body.toLowerCase();
            boolean deepTutorMark = lower.contains("deeptutor")
                    || lower.contains("\"status\":\"alive\"")
                    || lower.contains("\"status\": \"alive\"");
            boolean backendRoot = lower.contains("welcome to deeptutor api");
            boolean htmlLike = lower.contains("<html") || lower.contains("<!doctype html");

            if (backendRoot) {
                return new Result(KIND_BACKEND_PORT, ERR_NONE, code, elapsed,
                        "HTTP " + code + " · 这是后端 API 端口");
            }
            if (code >= 200 && code < 400) {
                if (deepTutorMark) {
                    return new Result(KIND_OK, ERR_NONE, code, elapsed,
                            "HTTP " + code + " · " + elapsed + " ms");
                }
                if (htmlLike) {
                    return new Result(KIND_NOT_DEEPTUTOR, ERR_NONE, code, elapsed,
                            "HTTP " + code + " · 返回了网页，未发现 DeepTutor 标识");
                }
                return new Result(KIND_NOT_DEEPTUTOR, ERR_NONE, code, elapsed,
                        "HTTP " + code + " · 返回内容很短或不是网页");
            }
            if (code == 503) {
                // 后端在启动中：/health/ready 在未就绪时返回 503
                return new Result(KIND_NOT_DEEPTUTOR, ERR_NONE, code, elapsed,
                        "HTTP 503 · 服务已响应但尚未就绪");
            }
            return new Result(KIND_NOT_DEEPTUTOR, ERR_NONE, code, elapsed, "HTTP " + code);
        } catch (UnknownHostException e) {
            return fail(ERR_DNS, start, "无法解析主机名 " + hostOf(url));
        } catch (SocketTimeoutException e) {
            return fail(ERR_TIMEOUT, start, "连接超时（6 秒）");
        } catch (ConnectException e) {
            return fail(ERR_REFUSED, start, "连接被拒绝：" + safeMessage(e));
        } catch (NoRouteToHostException e) {
            return fail(ERR_REFUSED, start, "网络不可达：" + safeMessage(e));
        } catch (SSLException e) {
            return fail(ERR_SSL, start, "TLS 失败：" + safeMessage(e));
        } catch (MalformedURLException e) {
            return fail(ERR_OTHER, start, "地址格式错误");
        } catch (Throwable t) {
            return fail(ERR_OTHER, start, safeMessage(t));
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static Result fail(int errorKind, long start, String detail) {
        return new Result(KIND_FAIL, errorKind, -1, System.currentTimeMillis() - start, detail);
    }

    private static String hostOf(String url) {
        try {
            return String.valueOf(new URL(url).getHost());
        } catch (Throwable t) {
            return url;
        }
    }

    private static String safeMessage(Throwable t) {
        String m = t.getMessage();
        if (m == null || m.trim().isEmpty()) return t.getClass().getSimpleName();
        return m.length() > 160 ? m.substring(0, 160) : m;
    }

    private static String readBody(HttpURLConnection conn, int max) {
        InputStream in = null;
        try {
            int code = conn.getResponseCode();
            in = (code >= 400) ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) return "";
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                int keep = Math.min(n, max - total);
                out.write(buf, 0, keep);
                total += keep;
                if (total >= max) break;
            }
            return out.toString("UTF-8");
        } catch (Throwable t) {
            return "";
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 仅在用户显式勾选“信任自签名证书”时使用，且只作用于本探针的连接。 */
    private static void applyTrustAll(HttpsURLConnection conn) {
        try {
            TrustManager[] trustAll = new TrustManager[]{new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }};
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, trustAll, new java.security.SecureRandom());
            conn.setSSLSocketFactory(ctx.getSocketFactory());
            conn.setHostnameVerifier(new HostnameVerifier() {
                @Override
                public boolean verify(String hostname, javax.net.ssl.SSLSession session) {
                    return true;
                }
            });
        } catch (Throwable ignored) {
        }
    }
}
