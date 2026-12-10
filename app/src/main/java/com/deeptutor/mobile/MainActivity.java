package com.deeptutor.mobile;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.PermissionRequest;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.deeptutor.mobile.embedded.EmbeddedRuntime;
import com.deeptutor.mobile.embedded.EmbeddedServerService;

import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * DeepTutor 移动端的唯一 Activity。
 *
 * 结构很简单：一个 WebView 承载 DeepTutor 自带的响应式 Web 界面，
 * 一层原生界面负责“连到哪台服务器”这件事——因为手机上唯一会出错、
 * 也唯一需要人类输入的信息就是服务地址。
 */
public class MainActivity extends Activity implements View.OnClickListener {

    private static final String TAG = "DeepTutorMobile";
    /** 与 build.gradle.kts / 构建脚本中的 versionName 保持一致。 */
    static final String APP_VERSION = "1.4.0";

    private static final String PREFS = "deeptutor_mobile";
    private static final String KEY_URL = "server_url";
    private static final String KEY_SELF_SIGNED = "trust_self_signed";

    private static final int REQ_FILE_CHOOSER = 4001;

    private static final int MENU_REFRESH = 1;
    private static final int MENU_HOME = 2;
    private static final int MENU_SERVER = 3;
    private static final int MENU_BROWSER = 4;
    private static final int MENU_ABOUT = 5;

    private WebView webView;
    private ProgressBar progress;
    private View menuBtn;
    private View errorView;
    private TextView errorMessage;
    private View setupScroll;
    private EditText urlInput;
    private TextView probeResult;
    private CheckBox selfSignedCheck;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private String baseUrl;
    private boolean trustSelfSigned;
    private boolean webVisible;
    private ValueCallback<Uri[]> pendingFileCallback;
    private PermissionRequest pendingPermissionRequest;
    private static final int REQ_MIC = 1002;
    private Uri pendingCameraUri;
    private long lastBackAt;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 必须在任何 WebView 实例化之前调用（布局里的 WebView 由 setContentView 创建），
        // 否则 WebView 远程调试（CDP）不会生效。
        WebView.setWebContentsDebuggingEnabled(true);
        setContentView(R.layout.activity_main);

        webView = findViewById(R.id.webview);
        progress = findViewById(R.id.progress);
        menuBtn = findViewById(R.id.menuBtn);
        errorView = findViewById(R.id.errorView);
        errorMessage = findViewById(R.id.errorMessage);
        setupScroll = findViewById(R.id.setupScroll);
        urlInput = findViewById(R.id.urlInput);
        probeResult = findViewById(R.id.probeResult);
        selfSignedCheck = findViewById(R.id.selfSigned);

        findViewById(R.id.btnProbe).setOnClickListener(this);
        findViewById(R.id.btnConnect).setOnClickListener(this);
        findViewById(R.id.btnRetry).setOnClickListener(this);
        findViewById(R.id.btnServer).setOnClickListener(this);
        findViewById(R.id.btnBrowser).setOnClickListener(this);
        menuBtn.setOnClickListener(this);
        findViewById(R.id.btnCopyCmd).setOnClickListener(this);
        findViewById(R.id.btnOpenTermux).setOnClickListener(this);
        findViewById(R.id.btnLocalCheck).setOnClickListener(this);
        findViewById(R.id.btnEmbedInit).setOnClickListener(this);
        findViewById(R.id.btnEmbedStart).setOnClickListener(this);
        findViewById(R.id.btnEmbedStop).setOnClickListener(this);
        findViewById(R.id.btnEmbedLog).setOnClickListener(this);
        findViewById(R.id.btnEmbedDiag).setOnClickListener(this);
        findViewById(R.id.btnEmbedExtras).setOnClickListener(this);
        EmbeddedRuntime.attach(this);
        renderEmbedStatus();

        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        baseUrl = prefs.getString(KEY_URL, null);
        trustSelfSigned = prefs.getBoolean(KEY_SELF_SIGNED, false);

        configureWebView();

        if (TextUtils.isEmpty(baseUrl)) {
            showSetup();
        } else {
            urlInput.setText(baseUrl);
            selfSignedCheck.setChecked(trustSelfSigned);
            loadBase(baseUrl);
        }
    }

    // ---------------------------------------------------------------- WebView

    private void configureWebView() {
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        // 不启用双指缩放：DeepTutor 的响应式布局本身就是给手机设计的，
        // 允许缩放只会让输入框和抽屉错位。
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setTextZoom(100);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setUserAgentString(s.getUserAgentString() + " DeepTutorAndroid/" + APP_VERSION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            // WebView 远程调试已在 onCreate 最开头开启（见上方说明）。
        }

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);

        webView.setWebViewClient(new AppWebViewClient());
        webView.setWebChromeClient(new AppChromeClient());

        webView.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                        String mimetype, long contentLength) {
                handleDownload(url, userAgent, contentDisposition, mimetype);
            }
        });
    }

    private void loadBase(String url) {
        baseUrl = url;
        webVisible = true;
        errorView.setVisibility(View.GONE);
        setupScroll.setVisibility(View.GONE);
        webView.setVisibility(View.VISIBLE);
        menuBtn.setVisibility(View.VISIBLE);
        webView.loadUrl(url);
    }

    private final class AppWebViewClient extends WebViewClient {

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            if (uri == null) return false;
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
            if (scheme.equals("http") || scheme.equals("https")) {
                // 站内跳转交给 WebView；跨站（OAuth、外链）交给系统浏览器
                return !isSameOrigin(uri);
            }
            // mailto: / tel: / intent: 等
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, uri));
            } catch (ActivityNotFoundException e) {
                Log.w(TAG, "no handler for " + scheme);
            }
            return true;
        }

        @Override
        public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
            progress.setVisibility(View.VISIBLE);
            progress.setProgress(8);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            progress.setVisibility(View.GONE);
            if (webVisible) {
                menuBtn.setVisibility(View.VISIBLE);
            }
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (request == null || !request.isForMainFrame()) return;
            int code = error == null ? -1 : error.getErrorCode();
            if (code == WebViewClient.ERROR_UNSUPPORTED_SCHEME
                    || code == WebViewClient.ERROR_REDIRECT_LOOP
                    || code == WebViewClient.ERROR_UNSAFE_RESOURCE) {
                return;
            }
            String desc = error == null || error.getDescription() == null
                    ? "" : String.valueOf(error.getDescription());
            showError(describeError(code, desc, request.getUrl()));
        }

        @Override
        public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                        android.webkit.WebResourceResponse response) {
            if (request == null || !request.isForMainFrame() || response == null) return;
            int status = response.getStatusCode();
            if (status == 503) {
                showError(getString(R.string.err_backend_starting));
            }
        }

        @Override
        public void onReceivedSslError(WebView view, SslErrorHandler handler,
                                       android.net.http.SslError error) {
            if (trustSelfSigned) {
                Log.w(TAG, "proceeding through SSL error (user opted in): " + error.getUrl());
                handler.proceed();
            } else {
                handler.cancel();
                showError(getString(R.string.err_ssl));
            }
        }
    }

    private final class AppChromeClient extends WebChromeClient {

        @Override
        public void onProgressChanged(WebView view, int newProgress) {
            if (newProgress >= 100) {
                progress.setVisibility(View.GONE);
            } else {
                progress.setVisibility(View.VISIBLE);
                progress.setProgress(newProgress);
            }
        }

        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                         FileChooserParams params) {
            if (pendingFileCallback != null) {
                pendingFileCallback.onReceiveValue(null);
                pendingFileCallback = null;
            }
            pendingFileCallback = callback;
            pendingCameraUri = null;

            Intent content;
            try {
                content = params.createIntent();
            } catch (Throwable t) {
                content = new Intent(Intent.ACTION_GET_CONTENT);
                content.addCategory(Intent.CATEGORY_OPENABLE);
                content.setType("*/*");
            }
            Intent chooser = Intent.createChooser(content, getString(R.string.choose_file));
            Intent camera = buildCameraIntent();
            if (camera != null) {
                chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{camera});
            }
            try {
                startActivityForResult(chooser, REQ_FILE_CHOOSER);
                return true;
            } catch (ActivityNotFoundException e) {
                pendingFileCallback = null;
                pendingCameraUri = null;
                return false;
            }
        }

        /**
         * WebView 里的 getUserMedia（语音输入）默认被拒，会显示
         * "Microphone permission denied."。这里按需申请运行时权限后再放行。
         */
        @Override
        public void onPermissionRequest(final PermissionRequest request) {
            runOnUiThread(() -> {
                boolean needsAudio = false;
                for (String resource : request.getResources()) {
                    if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)) {
                        needsAudio = true;
                    }
                }
                if (needsAudio
                        && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                        != PackageManager.PERMISSION_GRANTED) {
                    pendingPermissionRequest = request;
                    requestPermissions(
                            new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
                    return;
                }
                try {
                    request.grant(request.getResources());
                } catch (Throwable t) {
                    Log.w(TAG, "grant permission failed", t);
                }
            });
        }
    }

    /** 拍照上传：网课作业最常见的就是拍一张纸。 */
    private Intent buildCameraIntent() {
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME,
                    "deeptutor-" + System.currentTimeMillis() + ".jpg");
            values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.put(MediaStore.Images.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/DeepTutor");
            }
            Uri target = getContentResolver()
                    .insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (target == null) return null;
            Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            intent.putExtra(MediaStore.EXTRA_OUTPUT, target);
            intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (intent.resolveActivity(getPackageManager()) == null) return null;
            pendingCameraUri = target;
            return intent;
        } catch (Throwable t) {
            Log.w(TAG, "camera intent unavailable", t);
            return null;
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        if (requestCode == REQ_MIC) {
            PermissionRequest pending = pendingPermissionRequest;
            pendingPermissionRequest = null;
            if (pending != null) {
                boolean granted = grantResults.length > 0
                        && grantResults[0] == PackageManager.PERMISSION_GRANTED;
                try {
                    if (granted) {
                        pending.grant(pending.getResources());
                    } else {
                        pending.deny();
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "resolve permission request failed", t);
                }
            }
            return;
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_FILE_CHOOSER) {
            super.onActivityResult(requestCode, resultCode, data);
            return;
        }
        Uri[] result = null;
        if (resultCode == RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                int count = data.getClipData().getItemCount();
                ArrayList<Uri> uris = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    Uri uri = data.getClipData().getItemAt(i).getUri();
                    if (uri != null) uris.add(uri);
                }
                if (!uris.isEmpty()) {
                    result = uris.toArray(new Uri[0]);
                }
            } else if (data.getData() != null) {
                result = new Uri[]{data.getData()};
            }
        }
        if (result == null && resultCode == RESULT_OK && pendingCameraUri != null) {
            result = new Uri[]{pendingCameraUri};
        }
        if (pendingFileCallback != null) {
            pendingFileCallback.onReceiveValue(result);
            pendingFileCallback = null;
        }
        pendingCameraUri = null;
    }

    // ------------------------------------------------------------------ 下载

    private void handleDownload(String url, String userAgent, String contentDisposition, String mimeType) {
        if (url == null) return;
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            toast(getString(R.string.toast_blob_download));
            return;
        }
        try {
            String name = ServerProfile.guessFileName(contentDisposition, url, mimeType);
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
            if (!TextUtils.isEmpty(mimeType)) req.setMimeType(mimeType);
            if (!TextUtils.isEmpty(userAgent)) req.addRequestHeader("User-Agent", userAgent);
            String cookie = CookieManager.getInstance().getCookie(url);
            if (!TextUtils.isEmpty(cookie)) req.addRequestHeader("Cookie", cookie);
            req.setTitle(name);
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,
                    "DeepTutor/" + name);
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) throw new IllegalStateException("no DownloadManager");
            dm.enqueue(req);
            toast(getString(R.string.toast_download_started));
        } catch (Throwable t) {
            Log.w(TAG, "download failed", t);
            toast(getString(R.string.toast_download_failed));
        }
    }

    // ------------------------------------------------------------ 界面状态

    private void showSetup() {
        webVisible = false;
        errorView.setVisibility(View.GONE);
        webView.setVisibility(View.GONE);
        menuBtn.setVisibility(View.GONE);
        setupScroll.setVisibility(View.VISIBLE);
        if (!TextUtils.isEmpty(baseUrl)) {
            urlInput.setText(baseUrl);
        }
        selfSignedCheck.setChecked(trustSelfSigned);
        // 内置运行时若已存在但未解压，直接把页面滚到底部，让那张卡片可见（首启最容易漏掉）
        final View scroll = setupScroll;
        final boolean needsAttention = EmbeddedRuntime.hasBundledRuntime() && !EmbeddedRuntime.isExtracted();
        if (needsAttention) {
            scroll.post(() -> {
                try {
                    if (scroll instanceof android.widget.ScrollView) {
                        ((android.widget.ScrollView) scroll).fullScroll(View.FOCUS_DOWN);
                    }
                } catch (Throwable ignored) {
                }
            });
        }
        startStatusTicker();
    }

    private void showWeb() {
        stopStatusTicker();
        errorView.setVisibility(View.GONE);
        webView.setVisibility(View.VISIBLE);
        menuBtn.setVisibility(View.VISIBLE);
        setupScroll.setVisibility(View.GONE);
        webVisible = true;
    }

    private void showError(String message) {
        errorMessage.setText(message);
        errorView.setVisibility(View.VISIBLE);
        menuBtn.setVisibility(View.GONE);
        progress.setVisibility(View.GONE);
        if (errorView.getParent() != null) {
            errorView.bringToFront();
        }
    }

    private void hideError() {
        errorView.setVisibility(View.GONE);
    }

    private String describeError(int code, String description, Uri url) {
        String target = url == null ? String.valueOf(baseUrl) : url.toString();
        // 指向手机本机 3782：这是「内置运行时」的场景，不要给"电脑上 deeptutor start"那种误导提示
        if (url != null && ServerProfile.isLoopback(target)) {
            StringBuilder sb = new StringBuilder();
            sb.append("本机内置服务没有在运行。\n\n");
            sb.append("请回到连接向导底部 →「内置运行时」→ 先点「初始化运行时」，")
              .append("再点「启动内置服务」，等状态变绿后再连接。\n\n");
            sb.append("如果那个卡片提示“当前安装包未内置运行时”，说明安装的是 0.2 MB 的瘦客户端版本，")
              .append("需要换成 309 MB 的单 APK。");
            return sb.toString();
        }
        String reason;
        switch (code) {
            case WebViewClient.ERROR_HOST_LOOKUP:
                reason = "找不到主机（DNS 失败）。请检查地址拼写，或确认手机和电脑在同一网络。";
                break;
            case WebViewClient.ERROR_CONNECT:
                reason = "无法建立连接。请确认电脑上已运行 deeptutor start，且防火墙放行了该端口。";
                break;
            case WebViewClient.ERROR_TIMEOUT:
                reason = "连接超时。电脑可能在休眠、网络不稳定，或防火墙静默丢弃了请求。";
                break;
            case WebViewClient.ERROR_FAILED_SSL_HANDSHAKE:
                reason = "TLS 握手失败。若为自签名证书，请在设置里勾选“信任自签名证书”。";
                break;
            case WebViewClient.ERROR_UNSUPPORTED_SCHEME:
                reason = "不支持的地址协议。";
                break;
            default:
                reason = TextUtils.isEmpty(description) ? "未知错误。" : description;
                break;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(reason).append("\n\n").append(target);
        if (baseUrl != null && ServerProfile.isLoopback(baseUrl)) {
            sb.append("\n").append(getString(R.string.probe_localhost_hint));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------- 点击分发

    @Override
    public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.btnProbe) {
            runProbe();
        } else if (id == R.id.btnConnect) {
            connectFromInput();
        } else if (id == R.id.btnRetry) {
            hideError();
            if (TextUtils.isEmpty(baseUrl)) {
                showSetup();
            } else {
                loadBase(baseUrl);
            }
        } else if (id == R.id.btnServer) {
            hideError();
            showSetup();
        } else if (id == R.id.btnBrowser) {
            openInBrowser();
        } else if (id == R.id.menuBtn) {
            showMenu();
        } else if (id == R.id.btnCopyCmd) {
            copyStartCommand();
        } else if (id == R.id.btnOpenTermux) {
            openTermux();
        } else if (id == R.id.btnLocalCheck) {
            checkLocalService();
        } else if (id == R.id.btnEmbedInit) {
            initEmbedded();
        } else if (id == R.id.btnEmbedStart) {
            startEmbedded();
        } else if (id == R.id.btnEmbedStop) {
            stopEmbedded();
        } else if (id == R.id.btnEmbedLog) {
            showEmbedLog();
        } else if (id == R.id.btnEmbedDiag) {
            runEmbeddedDiagnostics();
        } else if (id == R.id.btnEmbedExtras) {
            installKnowledgeModule();
        }
    }

    /** 在 rootfs 里现场安装 knowledge 模块（当前包只带 server/providers/web）。 */
    private void installKnowledgeModule() {
        if (!EmbeddedRuntime.isExtracted()) {
            toast(getString(R.string.embed_no_runtime));
            return;
        }
        final TextView tv = findViewById(R.id.embedStatus);
        if (tv != null) {
            tv.setTextColor(Color.parseColor("#E8B45A"));
            tv.setText(getString(R.string.embed_kb_running));
        }
        startStatusTicker();
        toast(getString(R.string.embed_kb_running));
        io.execute(() -> EmbeddedRuntime.installExtras("knowledge,parsing,mastery,notebook,reading", new EmbeddedRuntime.Callback() {
            @Override
            public void onLog(String line, float progress) {
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    TextView t = findViewById(R.id.embedStatus);
                    if (t != null && line != null && !line.isEmpty()) t.setText(line);
                });
            }

            @Override
            public void onReady() {
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    renderEmbedStatus();
                });
            }

            @Override
            public void onError(String message) {
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    TextView t = findViewById(R.id.embedStatus);
                    if (t != null) {
                        t.setTextColor(Color.parseColor("#EE6B6B"));
                        t.setText(getString(R.string.embed_failed, message));
                    }
                });
            }
        }));
    }

    /** 环境自检：在本进程里直接试执行 proot，绕过服务与界面刷新，最快拿到真因。 */
    private void runEmbeddedDiagnostics() {
        toast("正在自检…");
        io.execute(() -> {
            final String report = EmbeddedRuntime.diagnostics();
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                new AlertDialog.Builder(this)
                        .setTitle(getString(R.string.embed_diag_title))
                        .setMessage(report)
                        .setPositiveButton(getString(R.string.embed_copy), (d, w) -> {
                            try {
                                ClipboardManager cm =
                                        (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                                if (cm != null) {
                                    cm.setPrimaryClip(ClipData.newPlainText("deep-tutor-diag", report));
                                    toast(getString(R.string.embed_log_copied));
                                }
                            } catch (Throwable t) {
                                Log.w(TAG, "copy diag failed", t);
                            }
                        })
                        .setNegativeButton(getString(R.string.embed_close), null)
                        .show();
            });
        });
    }

    /** 把内置服务的日志直接显示出来：用户不必装 adb 也能把真实报错交给我。 */
    private void showEmbedLog() {
        final String log = EmbeddedRuntime.tailLog(200);
        if (TextUtils.isEmpty(log.trim())) {
            toast(getString(R.string.embed_log_empty));
            return;
        }
        final String stateLine = "state=" + EmbeddedServerService.state
                + " / last=" + EmbeddedServerService.lastLine;
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.embed_log_title))
                .setMessage(stateLine + "\n\n" + log)
                .setPositiveButton(getString(R.string.embed_copy), (d, w) -> {
                    try {
                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("deep-tutor-log", stateLine + "\n\n" + log));
                            toast(getString(R.string.embed_log_copied));
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "copy log failed", t);
                    }
                })
                .setNegativeButton(getString(R.string.embed_close), null)
                .show();
    }

    // ------------------------------------------------------ 内置运行时（方案 B）

    private void renderEmbedStatus() {
        TextView tv = findViewById(R.id.embedStatus);
        if (tv == null) return;
        String state = EmbeddedServerService.state;
        String line = EmbeddedServerService.lastLine;
        if ("ready".equals(state)) {
            tv.setTextColor(Color.parseColor("#4CC38A"));
            tv.setText(getString(R.string.embed_ready));
        } else if ("error".equals(state)) {
            tv.setTextColor(Color.parseColor("#EE6B6B"));
            tv.setText(getString(R.string.embed_failed, line));
        } else if ("installing".equals(state) || "starting".equals(state)) {
            tv.setTextColor(Color.parseColor("#E8B45A"));
            tv.setText(line == null || line.isEmpty() ? getString(R.string.embed_installing) : line);
        } else {
            tv.setTextColor(Color.parseColor("#93A0AF"));
            tv.setText(getString(R.string.embed_status_idle));
        }
    }

    private void initEmbedded() {
        if (!EmbeddedRuntime.hasBundledRuntime()) {
            if (EmbeddedRuntime.isExtracted()) {
                toast(getString(R.string.embed_ready));
            } else {
                toast(getString(R.string.embed_no_runtime));
            }
            return;
        }
        final TextView tv = findViewById(R.id.embedStatus);
        if (tv != null) {
            tv.setTextColor(Color.parseColor("#E8B45A"));
            tv.setText(getString(R.string.embed_installing));
        }
        io.execute(new Runnable() {
            @Override
            public void run() {
                EmbeddedRuntime.install(new EmbeddedRuntime.Callback() {
                    @Override
                    public void onLog(String line, float progress) {
                        final String text = progress > 0
                                ? String.format(java.util.Locale.US, "%.0f%%  %s", progress * 100, line)
                                : line;
                        ui.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            TextView tv = findViewById(R.id.embedStatus);
                            if (tv != null) tv.setText(text);
                        });
                    }

                    @Override
                    public void onReady() {
                        ui.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            renderEmbedStatus();
                        });
                    }

                    @Override
                    public void onError(String message) {
                        ui.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            TextView tv = findViewById(R.id.embedStatus);
                            if (tv != null) {
                                tv.setTextColor(Color.parseColor("#EE6B6B"));
                                tv.setText(getString(R.string.embed_failed, message));
                            }
                        });
                    }
                });
            }
        });
        renderEmbedStatus();
    }

    private void startEmbedded() {
        // 允许"瘦包"（不带 assets）复用手机上已经解压好的运行时
        if (!EmbeddedRuntime.hasBundledRuntime() && !EmbeddedRuntime.isExtracted()) {
            toast(getString(R.string.embed_no_runtime));
            return;
        }
        try {
            Intent intent = new Intent(this, EmbeddedServerService.class);
            intent.setAction(EmbeddedServerService.ACTION_START);
            startForegroundService(intent);
            TextView tv = findViewById(R.id.embedStatus);
            if (tv != null) {
                tv.setTextColor(Color.parseColor("#E8B45A"));
                tv.setText(EmbeddedRuntime.isExtracted()
                        ? getString(R.string.embed_starting)
                        : getString(R.string.embed_installing));
            }
            startStatusTicker();
        } catch (Throwable t) {
            Log.w(TAG, "cannot start embedded service", t);
            toast(getString(R.string.embed_failed, String.valueOf(t.getMessage())));
        }
    }

    /** 服务在后台更新状态，界面需要定时把静态字段拉回来显示（本工程无 LiveData/Flow）。 */
    private void startStatusTicker() {
        ui.removeCallbacks(statusTick);
        ui.post(statusTick);
    }

    private void stopStatusTicker() {
        ui.removeCallbacks(statusTick);
    }

    private final Runnable statusTick = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isDestroyed()) return;
            if (setupScroll.getVisibility() == View.VISIBLE) {
                renderEmbedStatus();
            }
            ui.postDelayed(this, 1000L);
        }
    };

    private void stopEmbedded() {
        try {
            Intent intent = new Intent(this, EmbeddedServerService.class);
            intent.setAction(EmbeddedServerService.ACTION_STOP);
            startService(intent);
        } catch (Throwable t) {
            Log.w(TAG, "cannot stop embedded service", t);
        }
        EmbeddedRuntime.stop();
        renderEmbedStatus();
    }

    /** 把 Termux 里的启动命令放进剪贴板，省去用户找脚本路径。 */
    private void copyStartCommand() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) throw new IllegalStateException("no clipboard service");
            cm.setPrimaryClip(ClipData.newPlainText("deep-tutor-start", getString(R.string.local_cmd)));
            toast(getString(R.string.local_cmd_copied));
        } catch (Throwable t) {
            Log.w(TAG, "clipboard failed", t);
            toast(getString(R.string.local_cmd));
        }
    }

    /** 拉起 Termux（需要用户自己安装；没有就不报错，只提示）。 */
    private void openTermux() {
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage("com.termux");
            if (launch == null) {
                toast(getString(R.string.local_no_termux));
                return;
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(launch);
        } catch (Throwable t) {
            Log.w(TAG, "cannot open termux", t);
            toast(getString(R.string.local_no_termux));
        }
    }

    /** 探测手机本机的 127.0.0.1:3782，用于判断 Termux 里的服务是否已就绪。 */
    private void checkLocalService() {
        final TextView status = findViewById(R.id.localStatus);
        if (status == null) return;
        status.setVisibility(View.VISIBLE);
        status.setTextColor(Color.parseColor("#93A0AF"));
        status.setText(getString(R.string.local_checking));
        io.execute(new Runnable() {
            @Override
            public void run() {
                final ConnectionProbe.Result result =
                        ConnectionProbe.probe("http://127.0.0.1:3782", false);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) return;
                        TextView tv = findViewById(R.id.localStatus);
                        if (tv == null) return;
                        boolean up = result.kind == ConnectionProbe.KIND_OK
                                || (result.kind == ConnectionProbe.KIND_NOT_DEEPTUTOR
                                && result.httpStatus >= 200 && result.httpStatus < 400);
                        if (up) {
                            tv.setTextColor(Color.parseColor("#4CC38A"));
                            tv.setText(getString(R.string.local_up, result.detail));
                        } else {
                            tv.setTextColor(Color.parseColor("#E8B45A"));
                            tv.setText(getString(R.string.local_down));
                        }
                    }
                });
            }
        });
    }

    private void connectFromInput() {
        String raw = urlInput.getText() == null ? "" : urlInput.getText().toString();
        if (TextUtils.isEmpty(raw.trim())) {
            toast(getString(R.string.toast_need_url));
            return;
        }
        String normalized = ServerProfile.normalize(raw);
        if (normalized == null) {
            toast(getString(R.string.toast_invalid_url));
            return;
        }
        hideKeyboard();
        baseUrl = normalized;
        trustSelfSigned = selfSignedCheck.isChecked();
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(KEY_URL, baseUrl)
                .putBoolean(KEY_SELF_SIGNED, trustSelfSigned)
                .apply();
        urlInput.setText(baseUrl);
        showWeb();
        loadBase(baseUrl);
    }

    private void runProbe() {
        String normalized = ServerProfile.normalize(
                urlInput.getText() == null ? "" : urlInput.getText().toString());
        if (normalized == null) {
            toast(getString(R.string.toast_invalid_url));
            return;
        }
        final boolean trust = selfSignedCheck.isChecked();
        hideKeyboard();
        probeResult.setVisibility(View.VISIBLE);
        probeResult.setTextColor(Color.parseColor("#93A0AF"));
        probeResult.setText(getString(R.string.probe_testing));
        findViewById(R.id.btnProbe).setEnabled(false);
        findViewById(R.id.btnConnect).setEnabled(false);

        final String target = normalized;
        io.execute(new Runnable() {
            @Override
            public void run() {
                final ConnectionProbe.Result result = ConnectionProbe.probe(target, trust);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        // Activity 可能已被销毁（用户退出时探针还在飞）
                        if (isFinishing() || isDestroyed()) return;
                        findViewById(R.id.btnProbe).setEnabled(true);
                        findViewById(R.id.btnConnect).setEnabled(true);
                        renderProbeResult(target, result);
                    }
                });
            }
        });
    }

    private void renderProbeResult(String target, ConnectionProbe.Result result) {
        StringBuilder sb = new StringBuilder();
        int color;
        switch (result.kind) {
            case ConnectionProbe.KIND_OK:
                color = Color.parseColor("#4CC38A");
                sb.append(getString(R.string.probe_ok, result.detail));
                break;
            case ConnectionProbe.KIND_BACKEND_PORT:
                color = Color.parseColor("#E8B45A");
                sb.append("这是 DeepTutor 的后端 API 端口（").append(result.detail)
                        .append("）。请填 Web 前端端口，通常是 3782。");
                break;
            case ConnectionProbe.KIND_NOT_DEEPTUTOR:
                color = Color.parseColor("#E8B45A");
                sb.append(getString(R.string.probe_warn, result.detail));
                break;
            default:
                color = Color.parseColor("#EE6B6B");
                sb.append(getString(R.string.probe_fail, result.detail));
                break;
        }
        sb.append("\n").append(target);
        switch (result.errorKind) {
            case ConnectionProbe.ERR_DNS:
                sb.append("\n· 核对 IP/域名是否正确，手机是否连着同一个 Wi-Fi。");
                break;
            case ConnectionProbe.ERR_REFUSED:
                sb.append("\n· 电脑上是否在运行 deeptutor start？端口是否被防火墙拦截？");
                break;
            case ConnectionProbe.ERR_TIMEOUT:
                sb.append("\n· 试试用系统浏览器打开同一地址，判断是网络问题还是 App 问题。");
                break;
            case ConnectionProbe.ERR_SSL:
                sb.append("\n· 自签名证书需在下方勾选“信任自签名证书”，或改用 http。");
                break;
            default:
                break;
        }
        if (ServerProfile.isLoopback(target) && result.kind == ConnectionProbe.KIND_FAIL) {
            // 只有"连不上"时这条提示才成立；服务真的跑在手机本机（Termux）时不该误导用户
            sb.append("\n· ").append(getString(R.string.probe_localhost_hint));
        }
        probeResult.setTextColor(color);
        probeResult.setText(sb.toString());
    }

    // ----------------------------------------------------------------- 菜单

    private void showMenu() {
        android.widget.PopupMenu popup = new android.widget.PopupMenu(this, menuBtn);
        popup.getMenu().add(Menu.NONE, MENU_REFRESH, 1, R.string.menu_refresh);
        popup.getMenu().add(Menu.NONE, MENU_HOME, 2, R.string.menu_home);
        popup.getMenu().add(Menu.NONE, MENU_SERVER, 3, R.string.menu_server);
        popup.getMenu().add(Menu.NONE, MENU_BROWSER, 4, R.string.menu_browser);
        popup.getMenu().add(Menu.NONE, MENU_ABOUT, 5, R.string.menu_about);
        popup.setOnMenuItemClickListener(new android.widget.PopupMenu.OnMenuItemClickListener() {
            @Override
            public boolean onMenuItemClick(MenuItem item) {
                switch (item.getItemId()) {
                    case MENU_REFRESH:
                        if (TextUtils.isEmpty(baseUrl)) showSetup();
                        else webView.reload();
                        return true;
                    case MENU_HOME:
                        if (!TextUtils.isEmpty(baseUrl)) loadBase(baseUrl);
                        return true;
                    case MENU_SERVER:
                        showSetup();
                        return true;
                    case MENU_BROWSER:
                        openInBrowser();
                        return true;
                    case MENU_ABOUT:
                        showAbout();
                        return true;
                    default:
                        return false;
                }
            }
        });
        popup.show();
    }

    private void showAbout() {
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.about_title))
                .setMessage(getString(R.string.about_body, APP_VERSION))
                .setPositiveButton(getString(R.string.about_ok), null)
                .show();
    }

    private void openInBrowser() {
        if (TextUtils.isEmpty(baseUrl)) {
            toast(getString(R.string.toast_need_url));
            return;
        }
        // 优先打开当前页面（例如正在看的某本书），退回到服务首页
        String target = baseUrl;
        try {
            String current = webView == null ? null : webView.getUrl();
            if (!TextUtils.isEmpty(current) && !current.startsWith("about:")) {
                target = current;
            }
        } catch (Throwable ignored) {
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(target)));
        } catch (ActivityNotFoundException e) {
            toast(getString(R.string.toast_no_browser));
        }
    }

    // ------------------------------------------------------------- 生命周期

    @Override
    public void onBackPressed() {
        if (setupScroll.getVisibility() == View.VISIBLE) {
            if (!TextUtils.isEmpty(baseUrl)) {
                // 已经在用某个服务：返回等于回到浏览器
                showWeb();
                return;
            }
            super.onBackPressed();
            return;
        }
        if (webVisible && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBackAt < 2000) {
            super.onBackPressed();
        } else {
            lastBackAt = now;
            toast(getString(R.string.toast_back_again));
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        stopStatusTicker();
        if (webView != null) webView.onPause();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (webView != null) webView.onResume();
        if (setupScroll.getVisibility() == View.VISIBLE) startStatusTicker();
    }

    @Override
    protected void onDestroy() {
        io.shutdownNow();
        if (webView != null) {
            webView.setVisibility(View.GONE);
            webView.stopLoading();
            webView.loadUrl("about:blank");
            webView.removeAllViews();
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    // ----------------------------------------------------------------- 工具

    private boolean isSameOrigin(Uri uri) {
        try {
            Uri base = Uri.parse(baseUrl == null ? "" : baseUrl);
            String a = uri.getScheme() + "://" + uri.getHost() + ":" + uri.getPort();
            String b = base.getScheme() + "://" + base.getHost() + ":" + base.getPort();
            return a.equalsIgnoreCase(b);
        } catch (Throwable t) {
            return true;
        }
    }

    private void hideKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && getCurrentFocus() != null) {
                imm.hideSoftInputFromWindow(getCurrentFocus().getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
