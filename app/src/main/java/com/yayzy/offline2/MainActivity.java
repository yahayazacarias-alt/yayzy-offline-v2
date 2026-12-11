package com.yayzy.offline2;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

public class MainActivity extends Activity {
  private WebView webView;
  private final ExecutorService netPool = Executors.newFixedThreadPool(4);
  private final ExecutorService imgPool = Executors.newFixedThreadPool(6);
  private File imgCacheDir;

  private TextToSpeech tts;
  private boolean ttsReady = false;
  private boolean pendingWelcome = true;
  private long lastWelcomeMs = 0L;

  @SuppressWarnings("deprecation")
  private void bindCellularIfUnvalidated() {
    try {
      ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
      if (cm == null) return;
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        Network active = cm.getActiveNetwork();
        if (active != null) {
          NetworkCapabilities ac = cm.getNetworkCapabilities(active);
          if (ac != null && ac.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
              && !ac.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
            cm.bindProcessToNetwork(active);
            return;
          }
        }
        cm.bindProcessToNetwork(null);
      } else {
        for (Network n : cm.getAllNetworks()) {
          NetworkCapabilities nc = cm.getNetworkCapabilities(n);
          if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
              && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            ConnectivityManager.setProcessDefaultNetwork(n);
            return;
          }
        }
        ConnectivityManager.setProcessDefaultNetwork(null);
      }
    } catch (Exception ignored) {}
  }

  private void initMaleVoice() {
    tts = new TextToSpeech(this, status -> {
      if (status != TextToSpeech.SUCCESS || tts == null) return;
      try {
        Locale[] locales = { new Locale("pt", "MZ"), new Locale("pt", "PT"), new Locale("pt", "BR"), new Locale("pt") };
        for (Locale loc : locales) {
          int res = tts.setLanguage(loc);
          if (res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED) break;
        }
        boolean foundMale = false;
        Set<Voice> voices = tts.getVoices();
        if (voices != null) {
          Voice best = null;
          for (Voice v : voices) {
            if (v == null || v.getLocale() == null) continue;
            if (!"pt".equalsIgnoreCase(v.getLocale().getLanguage())) continue;
            String name = v.getName() != null ? v.getName().toLowerCase(Locale.US) : "";
            boolean maleHint = (name.contains("male") && !name.contains("female"))
              || name.contains("ptd") || name.contains("pte")
              || name.contains("pmj") || name.contains("jmn")
              || name.contains("homem") || name.contains("masc");
            if (maleHint) {
              if (best == null || !v.isNetworkConnectionRequired()) best = v;
            }
          }
          if (best != null) {
            tts.setVoice(best);
            foundMale = true;
          }
        }
        tts.setPitch(foundMale ? 0.86f : 0.72f);
        tts.setSpeechRate(0.94f);
        tts.setAudioAttributes(new AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_MEDIA)
          .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
          .build());
        ttsReady = true;
        if (pendingWelcome) {
          pendingWelcome = false;
          doSpeakWelcome();
        }
      } catch (Exception ignored) {}
    });
  }

  private void doSpeakWelcome() {
    if (!ttsReady || tts == null) { pendingWelcome = true; return; }
    long now = System.currentTimeMillis();
    if (now - lastWelcomeMs < 4500L) return;
    lastWelcomeMs = now;
    try {
      tts.speak("Seja bem-vindo ao yayzy offline", TextToSpeech.QUEUE_FLUSH, null, "yzy_welcome");
    } catch (Exception ignored) {}
  }

  @JavascriptInterface
  public void speakWelcome() {
    runOnUiThread(this::doSpeakWelcome);
  }

  @JavascriptInterface
  public void speakText(final String text) {
    runOnUiThread(() -> {
      if (!ttsReady || tts == null || text == null || text.trim().isEmpty()) return;
      try {
        String safe = text.length() > 3500 ? text.substring(0, 3500) : text;
        tts.speak(safe, TextToSpeech.QUEUE_FLUSH, null, "yzy_story");
      } catch (Exception ignored) {}
    });
  }

  @JavascriptInterface
  public void stopSpeak() {
    runOnUiThread(() -> {
      if (tts != null) {
        try { tts.stop(); } catch (Exception ignored) {}
      }
    });
  }

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    System.setProperty("java.net.preferIPv4Stack", "true");
    bindCellularIfUnvalidated();
    initMaleVoice();

    imgCacheDir = new File(getFilesDir(), "img_cache_v2");
    if (!imgCacheDir.exists()) imgCacheDir.mkdirs();

    FrameLayout root = new FrameLayout(this);
    root.setBackgroundColor(Color.parseColor("#07090F"));
    root.setFitsSystemWindows(true);

    webView = new WebView(this);
    webView.setBackgroundColor(Color.parseColor("#07090F"));
    webView.clearCache(true);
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

      @Override
      public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
        Uri uri = r.getUrl();
        if (uri != null && "yayzy.local".equals(uri.getHost()) && "/historias.js".equals(uri.getPath())) {
          try {
            Map<String, String> hdrs = new HashMap<>();
            hdrs.put("Access-Control-Allow-Origin", "*");
            return new WebResourceResponse("application/javascript", "UTF-8", 200, "OK", hdrs, getAssets().open("historias.js"));
          } catch (Exception ignored) {}
        }
        return super.shouldInterceptRequest(v, r);
      }
    });

    webView.loadDataWithBaseURL("https://yayzy.local/", readAsset("index.html"), "text/html", "UTF-8", "https://yayzy.local/");
  }

  private String hashName(String s) {
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
      StringBuilder sb = new StringBuilder();
      for (int i = 0; i < 16; i++) sb.append(String.format("%02x", d[i]));
      return sb.toString();
    } catch (Exception e) {
      return String.valueOf(s.hashCode());
    }
  }

  private String detectMimeFromBytes(byte[] d) {
    if (d == null || d.length < 12) return null;
    if ((d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8 && (d[2] & 0xFF) == 0xFF) return "image/jpeg";
    if ((d[0] & 0xFF) == 0x89 && d[1] == 0x50 && d[2] == 0x4E && d[3] == 0x47) return "image/png";
    if (d[0] == 0x47 && d[1] == 0x49 && d[2] == 0x46) return "image/gif";
    if (d[0] == 0x52 && d[1] == 0x49 && d[2] == 0x46 && d[3] == 0x46
        && d[8] == 0x57 && d[9] == 0x45 && d[10] == 0x42 && d[11] == 0x50) return "image/webp";
    if (d[0] == 0x42 && d[1] == 0x4D) return "image/bmp";
    return null;
  }

  private byte[] readFileBytes(File f) {
    try (FileInputStream fis = new FileInputStream(f);
         ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
      byte[] buf = new byte[8192];
      int n;
      while ((n = fis.read(buf)) > 0) baos.write(buf, 0, n);
      return baos.toByteArray();
    } catch (Exception e) {
      return null;
    }
  }

  private byte[] downloadImage(String urlStr, Network net) {
    String current = urlStr;
    HttpURLConnection conn = null;
    try {
      for (int hop = 0; hop < 4; hop++) {
        URL u = new URL(current);
        conn = (HttpURLConnection) (net != null ? net.openConnection(u) : u.openConnection());
        conn.setRequestMethod("GET");
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(12000);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36");
        conn.setRequestProperty("Accept", "image/*,*/*;q=0.8");
        int code = conn.getResponseCode();
        if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
          String loc = conn.getHeaderField("Location");
          conn.disconnect();
          conn = null;
          if (loc == null || loc.isEmpty()) return null;
          current = new URL(u, loc).toString();
          continue;
        }
        if (code >= 200 && code < 300) {
          ByteArrayOutputStream baos = new ByteArrayOutputStream();
          try (InputStream is = conn.getInputStream()) {
            byte[] buf = new byte[8192];
            int n, total = 0;
            while ((n = is.read(buf)) > 0) {
              total += n;
              if (total > 2 * 1024 * 1024) return null;
              baos.write(buf, 0, n);
            }
          }
          byte[] data = baos.toByteArray();
          if (detectMimeFromBytes(data) != null) return data;
        }
        return null;
      }
    } catch (Exception ignored) {
    } finally {
      if (conn != null) conn.disconnect();
    }
    return null;
  }

  private byte[] fetchImageWithFallbacks(String rawUrl) {
    String clean = rawUrl.trim().replace(" ", "%20");
    if (clean.startsWith("//")) clean = "http:" + clean;
    List<String> urls = new ArrayList<>();
    urls.add(clean);
    if (clean.startsWith("https://")) urls.add("http://" + clean.substring(8));
    else if (clean.startsWith("http://")) urls.add("https://" + clean.substring(7));

    for (String u : urls) {
      byte[] d = downloadImage(u, null);
      if (d != null) return d;
    }

    try {
      ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
      if (cm != null) {
        for (Network n : cm.getAllNetworks()) {
          NetworkCapabilities nc = cm.getNetworkCapabilities(n);
          if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
              && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            for (String u : urls) {
              byte[] d = downloadImage(u, n);
              if (d != null) return d;
            }
          }
        }
      }
    } catch (Exception ignored) {}
    return null;
  }

  private void sendImgResult(final String reqId, final String mime, final byte[] data) {
    if (isFinishing() || isDestroyed() || webView == null) return;
    final String b64 = (data != null && data.length > 0) ? Base64.encodeToString(data, Base64.NO_WRAP) : "";
    webView.post(() -> {
      if (!isFinishing() && !isDestroyed() && webView != null) {
        webView.evaluateJavascript("if(window.__imgDone)window.__imgDone('" + reqId + "','" + mime + "','" + b64 + "');", null);
      }
    });
  }

  @JavascriptInterface
  public void fetchImageAsync(final String reqId, final String urlStr) {
    if (urlStr == null || urlStr.trim().isEmpty()) {
      sendImgResult(reqId, "", null);
      return;
    }
    imgPool.execute(() -> {
      try {
        File cacheFile = new File(imgCacheDir, hashName(urlStr.trim()) + ".bin");
        if (cacheFile.exists() && cacheFile.length() > 16) {
          byte[] cached = readFileBytes(cacheFile);
          String mime = detectMimeFromBytes(cached);
          if (mime != null) {
            sendImgResult(reqId, mime, cached);
            return;
          }
        }
        bindCellularIfUnvalidated();
        byte[] data = fetchImageWithFallbacks(urlStr);
        String mime = detectMimeFromBytes(data);
        if (data != null && mime != null) {
          try {
            File tmp = new File(imgCacheDir, cacheFile.getName() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) { fos.write(data); }
            tmp.renameTo(cacheFile);
          } catch (Exception ignored) {}
          sendImgResult(reqId, mime, data);
        } else {
          sendImgResult(reqId, "", null);
        }
      } catch (Exception e) {
        sendImgResult(reqId, "", null);
      }
    });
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
    if (tts != null) {
      try { tts.stop(); tts.shutdown(); } catch (Exception ignored) {}
      tts = null;
    }
    netPool.shutdownNow();
    imgPool.shutdownNow();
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
      if (tts != null) { try { tts.stop(); } catch (Exception ignored) {} }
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
