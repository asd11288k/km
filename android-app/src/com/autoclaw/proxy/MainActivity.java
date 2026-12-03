package com.autoclaw.proxy;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.os.Message;
import android.view.Window;
import android.webkit.CookieManager;
import org.json.JSONObject;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.OutputStream;
import java.util.ArrayList;

public class MainActivity extends Activity {
    private static final int REQ_FILE_CHOOSER = 2001;
    private static final int REQ_CREATE_DOC = 2002;

    private WebView webView;
    private View statusDot;
    private TextView statusText;
    private Button toggleBtn;
    private LinearLayout placeholderView;
    private TextView placeholderText;

    private ValueCallback<Uri[]> filePathCallback;
    private String pendingExportContent;
    private boolean webLoaded;
    private String lastHandledCallbackUrl;
    private long lastHandledCallbackAt;

    private final LogBus.StateListener stateListener = new LogBus.StateListener() {
        @Override
        public void onStateChanged(int state, String detail) {
            updateHeaderUi(state, detail);
            if (state == LogBus.STATE_RUNNING) {
                placeholderView.setVisibility(View.GONE);
                webView.setVisibility(View.VISIBLE);
                if (!webLoaded) {
                    webLoaded = true;
                    webView.loadUrl(Prefs.consoleUrl(MainActivity.this));
                }
            } else if (state == LogBus.STATE_STOPPED || state == LogBus.STATE_ERROR) {
                webLoaded = false;
                webView.setVisibility(View.GONE);
                placeholderView.setVisibility(View.VISIBLE);
                if (state == LogBus.STATE_ERROR) {
                    placeholderText.setText("\u7f51\u5173\u542f\u52a8\u5f02\u5e38\uff08" + detail + "\uff09\uff0c\u8bf7\u70b9\u51fb\u53f3\u4e0a\u89d2\u300c\u65e5\u5fd7\u300d\u67e5\u770b\u8be6\u60c5\u3002");
                } else {
                    placeholderText.setText("\u7f51\u5173\u670d\u52a1\u5df2\u505c\u6b62\uff0c\u70b9\u51fb\u53f3\u4e0a\u89d2\u300c\u542f\u52a8\u300d\u5373\u53ef\u8fd0\u884c\u3002");
                }
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildRootLayout());
        setupWebView();
        LogBus.addStateListener(stateListener);

        if (Prefs.isAutoStart(this) && LogBus.getState() == LogBus.STATE_STOPPED) {
            GatewayService.start(this);
        }
    }

    @Override
    protected void onDestroy() {
        LogBus.removeStateListener(stateListener);
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (webView.getVisibility() == View.VISIBLE && webView.canGoBack()) {
            webView.goBack();
        } else {
            moveTaskToBack(true);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE_CHOOSER) {
            ValueCallback<Uri[]> cb = filePathCallback;
            filePathCallback = null;
            if (cb == null) return;
            if (resultCode == RESULT_OK && data != null) {
                ArrayList<Uri> uris = new ArrayList<Uri>();
                ClipData clip = data.getClipData();
                if (clip != null) {
                    for (int i = 0; i < clip.getItemCount(); i++) {
                        Uri u = clip.getItemAt(i).getUri();
                        if (u != null) uris.add(u);
                    }
                }
                if (uris.isEmpty() && data.getData() != null) {
                    uris.add(data.getData());
                }
                cb.onReceiveValue(uris.isEmpty() ? null : uris.toArray(new Uri[uris.size()]));
            } else {
                cb.onReceiveValue(null);
            }
        } else if (requestCode == REQ_CREATE_DOC) {
            String content = pendingExportContent;
            pendingExportContent = null;
            if (resultCode == RESULT_OK && data != null && data.getData() != null && content != null) {
                OutputStream out = null;
                try {
                    out = getContentResolver().openOutputStream(data.getData());
                    if (out != null) {
                        out.write(content.getBytes("UTF-8"));
                        out.flush();
                    }
                    Toast.makeText(this, "\u5bfc\u51fa\u6210\u529f", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Toast.makeText(this, "\u5bfc\u51fa\u5931\u8d25: " + e.getMessage(), Toast.LENGTH_LONG).show();
                } finally {
                    if (out != null) {
                        try { out.close(); } catch (Exception ignored) {}
                    }
                }
            }
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private View buildRootLayout() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0F172A"));
        root.setLayoutParams(new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(Color.parseColor("#111827"));
        topBar.setPadding(dp(12), dp(8), dp(8), dp(8));
        topBar.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        statusDot = new View(this);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(10), dp(10));
        dotLp.rightMargin = dp(8);
        statusDot.setLayoutParams(dotLp);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(Color.parseColor("#94A3B8"));
        statusDot.setBackground(dotBg);

        statusText = new TextView(this);
        statusText.setText("AutoClaw2API \u00b7 \u672a\u542f\u52a8");
        statusText.setTextColor(Color.parseColor("#F8FAFC"));
        statusText.setTextSize(13f);
        statusText.setTypeface(Typeface.DEFAULT_BOLD);
        statusText.setMaxLines(1);
        statusText.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        statusText.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String baseUrl = Prefs.consoleUrl(MainActivity.this) + "/v1";
                copyToClipboard("API Base URL", baseUrl);
                Toast.makeText(MainActivity.this, "\u5df2\u590d\u5236\u63a5\u53e3\u5730\u5740: " + baseUrl, Toast.LENGTH_SHORT).show();
            }
        });

        toggleBtn = makeBarButton("\u542f\u52a8", "#10B981", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int st = LogBus.getState();
                if (st == LogBus.STATE_RUNNING || st == LogBus.STATE_STARTING) {
                    GatewayService.stop(MainActivity.this);
                } else {
                    GatewayService.start(MainActivity.this);
                }
            }
        });

        Button reloadBtn = makeBarButton("\u5237\u65b0", "#334155", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (LogBus.getState() == LogBus.STATE_RUNNING) {
                    webView.loadUrl(Prefs.consoleUrl(MainActivity.this));
                } else {
                    GatewayService.start(MainActivity.this);
                }
            }
        });

        Button logBtn = makeBarButton("\u65e5\u5fd7", "#334155", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLogsDialog();
            }
        });

        Button settingsBtn = makeBarButton("\u8bbe\u7f6e", "#334155", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSettingsDialog();
            }
        });

        topBar.addView(statusDot);
        topBar.addView(statusText);
        topBar.addView(toggleBtn);
        topBar.addView(reloadBtn);
        topBar.addView(logBtn);
        topBar.addView(settingsBtn);
        root.addView(topBar);

        placeholderView = new LinearLayout(this);
        placeholderView.setOrientation(LinearLayout.VERTICAL);
        placeholderView.setGravity(Gravity.CENTER);
        placeholderView.setPadding(dp(24), dp(24), dp(24), dp(24));
        placeholderView.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        placeholderText = new TextView(this);
        placeholderText.setText("\u6b63\u5728\u542f\u52a8\u672c\u5730 AutoClaw2API \u7f51\u5173...");
        placeholderText.setTextColor(Color.parseColor("#CBD5E1"));
        placeholderText.setTextSize(15f);
        placeholderText.setGravity(Gravity.CENTER);
        placeholderView.addView(placeholderText);
        root.addView(placeholderView);

        webView = new WebView(this);
        webView.setVisibility(View.GONE);
        webView.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ));
        root.addView(webView);
        return root;
    }

    private Button makeSmallButton(String label, String bgHex) {
        return makeBarButton(label, bgHex, null);
    }

    private Button makeBarButton(String label, String bgHex, View.OnClickListener listener) {
        Button btn = new Button(this);
        btn.setText(label);
        btn.setTextSize(12f);
        btn.setAllCaps(false);
        btn.setTextColor(Color.WHITE);
        btn.setMinWidth(0);
        btn.setMinimumWidth(0);
        btn.setMinHeight(dp(32));
        btn.setMinimumHeight(dp(32));
        btn.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(6));
        bg.setColor(Color.parseColor(bgHex));
        btn.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.leftMargin = dp(6);
        btn.setLayoutParams(lp);
        btn.setOnClickListener(listener);
        return btn;
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void setupWebView() {
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowContentAccess(true);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        ws.setCacheMode(WebSettings.LOAD_DEFAULT);
        ws.setSupportMultipleWindows(true);
        ws.setJavaScriptCanOpenWindowsAutomatically(true);

        webView.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (isOAuthCallbackUrl(url)) {
                    handleOAuthCallbackUrl(url);
                    return true;
                }
                if (url != null && (url.startsWith("http://") || url.startsWith("https://")) && !isLocalConsoleUrl(url)) {
                    openOAuthOrExternalUrl(url);
                    return true;
                }
                return false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                injectBlobDownloadHook(view);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request != null && request.isForMainFrame()) {
                    Uri u = request.getUrl();
                    String failedUrl = u != null ? u.toString() : "";
                    if (isOAuthCallbackUrl(failedUrl)) {
                        handleOAuthCallbackUrl(failedUrl);
                        return;
                    }
                    if (isLocalConsoleUrl(failedUrl) && LogBus.getState() == LogBus.STATE_RUNNING) {
                        webView.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (LogBus.getState() == LogBus.STATE_RUNNING) {
                                    webView.loadUrl(Prefs.consoleUrl(MainActivity.this));
                                }
                            }
                        }, 800);
                    }
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                final WebView tmp = new WebView(MainActivity.this);
                tmp.setWebViewClient(new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView v, String url) {
                        if (url != null && url.length() > 0) {
                            openOAuthOrExternalUrl(url);
                        }
                        try { tmp.destroy(); } catch (Exception ignored) {}
                        return true;
                    }
                });
                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(tmp);
                resultMsg.sendToTarget();
                return true;
            }
            @Override
            public boolean onShowFileChooser(
                WebView webView,
                ValueCallback<Uri[]> callback,
                FileChooserParams fileChooserParams
            ) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                try {
                    startActivityForResult(intent, REQ_FILE_CHOOSER);
                    return true;
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
            }
        });
    }

    private boolean isLocalConsoleUrl(String url) {
        if (url == null) return false;
        try {
            Uri u = Uri.parse(url);
            String host = u.getHost();
            int port = u.getPort();
            int gatewayPort = Prefs.getPort(this);
            return ("127.0.0.1".equals(host) || "localhost".equals(host)) && port == gatewayPort;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean isOAuthCallbackUrl(String url) {
        if (url == null) return false;
        try {
            Uri u = Uri.parse(url);
            String host = u.getHost();
            String path = u.getPath();
            boolean isLoopback = "localhost".equalsIgnoreCase(host)
                || "127.0.0.1".equals(host)
                || "::1".equals(host);
            return isLoopback && path != null && path.startsWith("/auth/callback-");
        } catch (Exception e) {
            return false;
        }
    }

    private void openInSystemBrowser(String url) {
        try {
            Intent it = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(it);
        } catch (Exception e) {
            Toast.makeText(this, "\u65e0\u6cd5\u6253\u5f00\u6d4f\u89c8\u5668: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void handleOAuthCallbackUrl(final String callbackUrl) {
        if (callbackUrl == null || callbackUrl.trim().length() == 0) return;
        long now = System.currentTimeMillis();
        if (callbackUrl.equals(lastHandledCallbackUrl) && (now - lastHandledCallbackAt) < 15000L) {
            return;
        }
        lastHandledCallbackUrl = callbackUrl;
        lastHandledCallbackAt = now;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("oauth_callback", callbackUrl));
                    }
                } catch (Exception ignored) {}
                Toast.makeText(MainActivity.this, "\u5df2\u6355\u83b7\u56de\u8c03\uff0c\u6b63\u5728\u81ea\u52a8\u5b8c\u6210\u767b\u5f55...", Toast.LENGTH_SHORT).show();
                String js = "(function(){"
                    + "var u=" + JSONObject.quote(callbackUrl) + ";"
                    + "var inp=document.getElementById('oauthCallbackInput');"
                    + "if(inp){inp.value=u;}"
                    + "if(typeof submitOAuthCallback==='function'){submitOAuthCallback();}"
                    + "})();";
                if (webView != null) {
                    webView.evaluateJavascript(js, null);
                }
            }
        });
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void openOAuthOrExternalUrl(final String url) {
        if (url == null || url.trim().length() == 0) return;
        if (isOAuthCallbackUrl(url)) {
            handleOAuthCallbackUrl(url);
            return;
        }
        String lower = url.toLowerCase();
        if (lower.indexOf("accounts.google.com") >= 0) {
            openInSystemBrowser(url);
            return;
        }
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                final Dialog dlg = new Dialog(MainActivity.this, android.R.style.Theme_Material_NoActionBar);
                dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

                LinearLayout box = new LinearLayout(MainActivity.this);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setBackgroundColor(Color.parseColor("#0b1220"));
                box.setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                ));

                LinearLayout bar = new LinearLayout(MainActivity.this);
                bar.setOrientation(LinearLayout.HORIZONTAL);
                bar.setGravity(Gravity.CENTER_VERTICAL);
                bar.setBackgroundColor(Color.parseColor("#111827"));
                bar.setPadding(dp(12), dp(10), dp(12), dp(10));

                TextView title = new TextView(MainActivity.this);
                title.setText("\u7f51\u9875\u6388\u6743\u767b\u5f55");
                title.setTextColor(Color.WHITE);
                title.setTextSize(14f);
                title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                final WebView popup = new WebView(MainActivity.this);
                Button extBtn = makeSmallButton("\u6d4f\u89c8\u5668", "#334155");
                extBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String cur = popup.getUrl();
                        openInSystemBrowser(cur != null && cur.length() > 0 ? cur : url);
                    }
                });

                Button closeBtn = makeSmallButton("\u5173\u95ed", "#dc2626");
                closeBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dlg.dismiss();
                    }
                });

                bar.addView(title);
                bar.addView(extBtn);
                bar.addView(closeBtn);
                box.addView(bar);

                popup.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
                ));
                WebSettings pws = popup.getSettings();
                pws.setJavaScriptEnabled(true);
                pws.setDomStorageEnabled(true);
                pws.setDatabaseEnabled(true);
                pws.setUseWideViewPort(true);
                pws.setLoadWithOverviewMode(true);
                pws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
                try {
                    CookieManager.getInstance().setAcceptCookie(true);
                    CookieManager.getInstance().setAcceptThirdPartyCookies(popup, true);
                } catch (Exception ignored) {}

                final boolean[] cbFired = new boolean[] { false };
                popup.setWebViewClient(new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView v, String nextUrl) {
                        if (isOAuthCallbackUrl(nextUrl)) {
                            if (!cbFired[0]) {
                                cbFired[0] = true;
                                dlg.dismiss();
                                handleOAuthCallbackUrl(nextUrl);
                            }
                            return true;
                        }
                        return false;
                    }

                    @Override
                    public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                        super.onReceivedError(v, req, err);
                        if (req != null && req.isForMainFrame() && req.getUrl() != null) {
                            String failed = req.getUrl().toString();
                            if (isOAuthCallbackUrl(failed) && !cbFired[0]) {
                                cbFired[0] = true;
                                dlg.dismiss();
                                handleOAuthCallbackUrl(failed);
                            }
                        }
                    }
                });

                dlg.setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(DialogInterface dialog) {
                        try {
                            popup.stopLoading();
                            popup.destroy();
                        } catch (Exception ignored) {}
                    }
                });

                box.addView(popup);
                dlg.setContentView(box);
                dlg.show();
                popup.loadUrl(url);
            }
        });
    }

    private void injectBlobDownloadHook(WebView view) {
        if (view == null) return;
        String js = "(function(){"
            + "if(window.__autoclawBlobHooked)return;"
            + "window.__autoclawBlobHooked=true;"
            + "var orig=HTMLAnchorElement.prototype.click;"
            + "HTMLAnchorElement.prototype.click=function(){"
            + "if(this.href&&this.href.indexOf('blob:')===0&&this.download&&window.AndroidBridge){"
            + "var fn=this.download||'autoclaw_export.json';"
            + "fetch(this.href).then(function(r){return r.text();}).then(function(t){window.AndroidBridge.saveTextFile(fn,t);});"
            + "return;}"
            + "return orig.apply(this,arguments);};})();";
        view.evaluateJavascript(js, null);
    }

    public class AndroidBridge {
        @JavascriptInterface
        public void saveTextFile(final String filename, final String content) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    pendingExportContent = content;
                    String name = (filename == null || filename.trim().length() == 0)
                        ? "autoclaw_export.json" : filename;
                    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("application/json");
                    intent.putExtra(Intent.EXTRA_TITLE, name);
                    startActivityForResult(intent, REQ_CREATE_DOC);
                }
            });
        }
    }

    private void updateHeaderUi(int state, String detail) {
        String dotColor;
        String label;
        if (state == LogBus.STATE_RUNNING) {
            dotColor = "#10B981";
            label = "\u8fd0\u884c\u4e2d \u00b7 " + detail;
        } else if (state == LogBus.STATE_STARTING) {
            dotColor = "#F59E0B";
            label = "\u542f\u52a8\u4e2d...";
        } else if (state == LogBus.STATE_ERROR) {
            dotColor = "#EF4444";
            label = "\u5f02\u5e38 \u00b7 " + detail;
        } else {
            dotColor = "#94A3B8";
            label = "\u5df2\u505c\u6b62";
        }
        if (statusDot.getBackground() instanceof GradientDrawable) {
            ((GradientDrawable) statusDot.getBackground()).setColor(Color.parseColor(dotColor));
        }
        statusText.setText(label);
        boolean active = (state == LogBus.STATE_RUNNING || state == LogBus.STATE_STARTING);
        toggleBtn.setText(active ? "\u505c\u6b62" : "\u542f\u52a8");
        if (toggleBtn.getBackground() instanceof GradientDrawable) {
            ((GradientDrawable) toggleBtn.getBackground()).setColor(
                Color.parseColor(active ? "#EF4444" : "#10B981")
            );
        }
    }

    private void showLogsDialog() {
        final TextView tv = new TextView(this);
        String snap = LogBus.snapshot();
        tv.setText(snap.length() > 0 ? snap : "\u6682\u65e0\u65e5\u5fd7\u8f93\u51fa");
        tv.setTextSize(11f);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextColor(Color.parseColor("#E2E8F0"));
        tv.setBackgroundColor(Color.parseColor("#0B1120"));
        tv.setPadding(dp(12), dp(12), dp(12), dp(12));
        tv.setTextIsSelectable(true);

        final ScrollView scroll = new ScrollView(this);
        scroll.addView(tv);
        scroll.post(new Runnable() {
            @Override
            public void run() {
                scroll.fullScroll(View.FOCUS_DOWN);
            }
        });

        final LogBus.LogListener listener = new LogBus.LogListener() {
            @Override
            public void onLogLine(String line) {
                if ("\u6682\u65e0\u65e5\u5fd7\u8f93\u51fa".equals(tv.getText().toString())) {
                    tv.setText(line);
                } else {
                    tv.append("\n" + line);
                }
                scroll.post(new Runnable() {
                    @Override
                    public void run() {
                        scroll.fullScroll(View.FOCUS_DOWN);
                    }
                });
            }
        };
        LogBus.addLogListener(listener);

        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle("\u7f51\u5173\u8fd0\u884c\u65e5\u5fd7")
            .setView(scroll)
            .setPositiveButton("\u5173\u95ed", null)
            .setNeutralButton("\u590d\u5236", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int w) {
                    copyToClipboard("AutoClawProxy Logs", LogBus.snapshot());
                    Toast.makeText(MainActivity.this, "\u5df2\u590d\u5236\u65e5\u5fd7", Toast.LENGTH_SHORT).show();
                }
            })
            .setNegativeButton("\u6e05\u7a7a", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int w) {
                    LogBus.clear();
                    Toast.makeText(MainActivity.this, "\u65e5\u5fd7\u5df2\u6e05\u7a7a", Toast.LENGTH_SHORT).show();
                }
            })
            .create();
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                LogBus.removeLogListener(listener);
            }
        });
        dialog.show();
    }

    private void showSettingsDialog() {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(20), dp(12), dp(20), dp(8));

        TextView portLabel = new TextView(this);
        portLabel.setText("\u76d1\u542c\u7aef\u53e3\uff081024 - 65535\uff09");
        portLabel.setTextSize(13f);

        final EditText portInput = new EditText(this);
        portInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        portInput.setText(String.valueOf(Prefs.getPort(this)));

        final CheckBox lanCheck = new CheckBox(this);
        lanCheck.setText("\u5141\u8bb8\u5c40\u57df\u7f51\u8bbe\u5907\u8bbf\u95ee\uff080.0.0.0\uff09");
        lanCheck.setChecked(Prefs.isAllowLan(this));

        final CheckBox autoStartCheck = new CheckBox(this);
        autoStartCheck.setText("\u6253\u5f00 App \u65f6\u81ea\u52a8\u542f\u52a8\u7f51\u5173");
        autoStartCheck.setChecked(Prefs.isAutoStart(this));

        int port = Prefs.getPort(this);
        TextView apiInfo = new TextView(this);
        apiInfo.setText("\n\u672c\u673a\u63a5\u53e3\u5730\u5740\uff1a\n"
            + "OpenAI: http://127.0.0.1:" + port + "/v1\n"
            + "Anthropic: http://127.0.0.1:" + port);
        apiInfo.setTextSize(12f);

        container.addView(portLabel);
        container.addView(portInput);
        container.addView(lanCheck);
        container.addView(autoStartCheck);
        container.addView(apiInfo);

        new AlertDialog.Builder(this)
            .setTitle("\u7f51\u5173\u8bbe\u7f6e")
            .setView(container)
            .setPositiveButton("\u4fdd\u5b58\u5e76\u91cd\u542f", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int w) {
                    int newPort = 8080;
                    try {
                        newPort = Integer.parseInt(portInput.getText().toString().trim());
                    } catch (Exception ignored) {}
                    Prefs.setPort(MainActivity.this, newPort);
                    Prefs.setAllowLan(MainActivity.this, lanCheck.isChecked());
                    Prefs.setAutoStart(MainActivity.this, autoStartCheck.isChecked());
                    webLoaded = false;
                    GatewayService.restart(MainActivity.this);
                    Toast.makeText(MainActivity.this, "\u5df2\u5e94\u7528\u8bbe\u7f6e\u5e76\u91cd\u542f\u7f51\u5173", Toast.LENGTH_SHORT).show();
                }
            })
            .setNegativeButton("\u53d6\u6d88", null)
            .show();
    }

    private void copyToClipboard(String label, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
        }
    }
}
