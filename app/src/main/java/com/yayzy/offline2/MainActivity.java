package com.yayzy.offline2;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

public class MainActivity extends Activity {
  private WebView webView;
  private final ExecutorService netPool = Executors.newFixedThreadPool(4);

  private void bindCellularIfUnvalidated() {
    try {
      ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
      if (cm == null) return;
      Network active = cm.getActiveNetwork();
      if (active != null) {
        NetworkCapabilities ac = cm.getNetworkCapabilities(active);
        if (ac != null && ac.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
          cm.bindProcessToNetwork(null);
          return;
        }
      }
      for (Network n : cm.getAllNetworks()) {
        NetworkCapabilities nc = cm.getNetworkCapabilities(n);
        if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)) {
          cm.bindProcessToNetwork(n);
          return;
        }
      }
      cm.bindProcessToNetwork(null);
    } catch (Exception ignored) {}
  }

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    System.setProperty("java.net.preferIPv4Stack", "true");
    bindCellularIfUnvalidated();

    FrameLayout root = new FrameLayout(this);
    root.setBackgroundColor(Color.parseColor("#07090F"));
    root.setFitsSystemWindows(true);

    webView = new WebView(this);
    webView.setBackgroundColor(Color.parseColor("#07090F"));
    root.addView(webView, new FrameLayout.LayoutParams(
      FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    setContentView(root);

    WebSettings s = webView.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    s.setDatabaseEnabled(true);
    s.setAllowFileAccess(true);
    s.setAllowContentAccess(true);
    s.setMediaPlaybackRequiresUserGesture(false);
    s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);

    webView.addJavascriptInterface(this, "AndroidBridge");
    webView.addJavascriptInterface(this, "AndroidPlayer");
    webView.setWebChromeClient(new WebChromeClient());
    webView.setWebViewClient(new WebViewClient() {
      @Override
      public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
        String u = r.getUrl().toString();
        if (u.startsWith("https://wa.me/") || u.startsWith("whatsapp:") || u.startsWith("tel:") || u.startsWith("idm:") || u.startsWith("intent:")) {
          try { startActivity(new Intent(Intent.ACTION_VIEW, r.getUrl())); } catch (Exception ignored) {}
          return true;
        }
        return false;
      }
    });

    webView.loadDataWithBaseURL("https://yayzy.local/", readAsset("index.html"), "text/html", "UTF-8", "https://yayzy.local/");
  }

  @Override
  protected void onResume() {
    super.onResume();
    bindCellularIfUnvalidated();
    if (webView != null) {
      webView.post(() -> webView.evaluateJavascript("if(window.onAppResume)window.onAppResume();", null));
    }
  }

  @Override
  protected void onDestroy() {
    super.onDestroy();
    netPool.shutdownNow();
  }

  @JavascriptInterface
  public String getAppDeviceId() {
    try {
      String aid = Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID);
      if (aid == null || aid.trim().isEmpty()) aid = Build.BRAND + "-" + Build.MODEL + "-" + Build.BOARD;
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      byte[] d = md.digest(("YZY_NEW_DEV_2026_V3|" + aid).getBytes(StandardCharsets.UTF_8));
      StringBuilder sb = new StringBuilder();
      for (byte b : d) sb.append(String.format("%02X", b));
      return "MZ-" + sb.substring(0, 4) + "-" + sb.substring(4, 8);
    } catch (Exception e) {
      return "MZ-0000-0000";
    }
  }

  private void sendAsyncResult(final String reqId, final JSONObject out) {
    if (isFinishing() || isDestroyed() || webView == null) return;
    final String b64 = Base64.encodeToString(out.toString().getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    webView.post(() -> {
      if (!isFinishing() && !isDestroyed() && webView != null) {
        webView.evaluateJavascript("if(window.__bridgeDone)window.__bridgeDone('" + reqId + "','" + b64 + "');", null);
      }
    });
  }

  @JavascriptInterface
  public void httpGetAsync(final String reqId, final String urlStr, final String apiKey, final String deviceId, final int timeoutMs) {
    netPool.execute(() -> {
      bindCellularIfUnvalidated();
      JSONObject out = new JSONObject();
      HttpURLConnection conn = null;
      int tm = timeoutMs > 0 ? timeoutMs : 12000;
      try {
        conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(tm);
        conn.setReadTimeout(tm);
        if (apiKey != null && !apiKey.isEmpty()) conn.setRequestProperty("X-Api-Key", apiKey);
        if (deviceId != null && !deviceId.isEmpty()) conn.setRequestProperty("Device-Id", deviceId);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("Cache-Control", "no-cache");
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36");
        int code = conn.getResponseCode();
        long srvDate = conn.getDate();
        InputStream is = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
        StringBuilder sb = new StringBuilder();
        if (is != null) {
          try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
          }
        }
        out.put("ok", code >= 200 && code < 300);
        out.put("status", code);
        out.put("serverTime", srvDate);
        out.put("body", sb.toString());
      } catch (Exception e) {
        try { out.put("ok", false); out.put("status", 0); out.put("error", String.valueOf(e.getMessage())); } catch (Exception ignored) {}
      } finally {
        if (conn != null) conn.disconnect();
      }
      sendAsyncResult(reqId, out);
    });
  }

  @JavascriptInterface
  public void githubApiAsync(final String reqId, final String method, final String urlStr, final String token, final String bodyJson) {
    netPool.execute(() -> {
      JSONObject out = new JSONObject();
      HttpURLConnection conn = null;
      try {
        conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(12000);
        conn.setRequestProperty("Authorization", "Bearer " + token);
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        conn.setRequestProperty("User-Agent", "yayzy-offline-v2");
        if (bodyJson != null && !bodyJson.isEmpty()) {
          conn.setDoOutput(true);
          conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
          try (OutputStream os = conn.getOutputStream()) {
            os.write(bodyJson.getBytes(StandardCharsets.UTF_8));
          }
        }
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
        StringBuilder sb = new StringBuilder();
        if (is != null) {
          try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
          }
        }
        out.put("ok", code >= 200 && code < 300);
        out.put("status", code);
        out.put("body", sb.toString());
      } catch (Exception e) {
        try { out.put("ok", false); out.put("status", 0); out.put("error", String.valueOf(e.getMessage())); } catch (Exception ignored) {}
      } finally {
        if (conn != null) conn.disconnect();
      }
      sendAsyncResult(reqId, out);
    });
  }

  @JavascriptInterface
  public void playMovTv(String url, String title, String tvId, double expiresAtMs) {
    runOnUiThread(() -> {
      Intent i = new Intent(MainActivity.this, PlayerActivity.class);
      i.putExtra("url", url);
      i.putExtra("title", title);
      i.putExtra("tvId", tvId);
      i.putExtra("expiresAt", (long) expiresAtMs);
      startActivity(i);
    });
  }

  private String readAsset(String name) {
    StringBuilder sb = new StringBuilder();
    try (InputStream is = getAssets().open(name);
         BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
      String line;
      while ((line = br.readLine()) != null) sb.append(line).append('\n');
    } catch (Exception e) { return ""; }
    return sb.toString();
  }

  @Override
  public void onBackPressed() {
    if (webView != null && webView.canGoBack()) webView.goBack();
    else super.onBackPressed();
  }
}
