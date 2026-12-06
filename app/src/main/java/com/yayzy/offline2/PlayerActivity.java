package com.yayzy.offline2;

import android.app.Activity;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.ui.PlayerView;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

public class PlayerActivity extends Activity {
  private ExoPlayer player;
  private PlayerView playerView;
  private ProgressBar progressBar;
  private LinearLayout errorBox;
  private TextView errorText;
  private TextView statusLabel;

  private String currentUrl = "";
  private String title = "yayzy offline";
  private String tvId = "";
  private long expiresAt = 0L;
  private int liveRenewCount = 0;
  private int stallSeconds = 0;
  private boolean renewing = false;
  private final Handler mainHandler = new Handler(Looper.getMainLooper());

  private final Runnable watchDog = new Runnable() {
    @Override
    public void run() {
      if (isFinishing() || isDestroyed()) return;
      if (expiresAt > 0 && System.currentTimeMillis() >= expiresAt) {
        Toast.makeText(PlayerActivity.this, "A sua chave expirou!", Toast.LENGTH_LONG).show();
        finish();
        return;
      }
      if (player != null && !tvId.isEmpty() && !renewing && errorBox.getVisibility() != View.VISIBLE) {
        if (player.getPlaybackState() == Player.STATE_BUFFERING) {
          stallSeconds++;
          if (stallSeconds >= 15) { stallSeconds = 0; renewMovTvAndPlay(); }
        } else {
          stallSeconds = 0;
        }
      }
      mainHandler.postDelayed(this, 1000L);
    }
  };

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
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    getWindow().getDecorView().setSystemUiVisibility(
      View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);

    String raw = getIntent().getStringExtra("url");
    if (raw != null) currentUrl = raw.trim().replace(" ", "%20");
    String t = getIntent().getStringExtra("title");
    if (t != null && !t.isEmpty()) title = t;
    String id = getIntent().getStringExtra("tvId");
    if (id != null) tvId = id.trim();
    expiresAt = getIntent().getLongExtra("expiresAt", 0L);

    FrameLayout root = new FrameLayout(this);
    root.setBackgroundColor(Color.BLACK);

    playerView = new PlayerView(this);
    playerView.setBackgroundColor(Color.BLACK);
    playerView.setKeepScreenOn(true);
    root.addView(playerView, new FrameLayout.LayoutParams(
      FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

    progressBar = new ProgressBar(this);
    root.addView(progressBar, new FrameLayout.LayoutParams(
      FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

    LinearLayout topBar = new LinearLayout(this);
    topBar.setOrientation(LinearLayout.HORIZONTAL);
    topBar.setGravity(Gravity.CENTER_VERTICAL);
    topBar.setBackgroundColor(0x99000000);
    topBar.setPadding(24, 16, 24, 16);

    TextView back = new TextView(this);
    back.setText("←  " + title);
    back.setTextColor(Color.WHITE);
    back.setTextSize(14f);
    back.setOnClickListener(v -> finish());
    topBar.addView(back, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

    statusLabel = new TextView(this);
    statusLabel.setTextColor(0xFF34D399);
    statusLabel.setTextSize(11f);
    statusLabel.setText(tvId.isEmpty() ? "FILME HD" : "AO VIVO");
    topBar.addView(statusLabel);

    root.addView(topBar, new FrameLayout.LayoutParams(
      FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP));

    errorBox = new LinearLayout(this);
    errorBox.setOrientation(LinearLayout.VERTICAL);
    errorBox.setGravity(Gravity.CENTER);
    errorBox.setBackgroundColor(0xEE0B0E17);
    errorBox.setPadding(36, 28, 36, 28);
    errorBox.setVisibility(View.GONE);

    errorText = new TextView(this);
    errorText.setTextColor(Color.WHITE);
    errorText.setTextSize(13f);
    errorText.setGravity(Gravity.CENTER);
    errorText.setPadding(0, 0, 0, 20);
    errorBox.addView(errorText);

    Button retryBtn = new Button(this);
    retryBtn.setText("Tentar Novamente");
    retryBtn.setAllCaps(false);
    retryBtn.setTextColor(Color.WHITE);
    retryBtn.setBackgroundColor(0xFFFF1744);
    retryBtn.setPadding(32, 12, 32, 12);
    retryBtn.setOnClickListener(v -> {
      liveRenewCount = 0;
      if (!tvId.isEmpty()) renewMovTvAndPlay(); else startPlayback();
    });
    errorBox.addView(retryBtn);

    root.addView(errorBox, new FrameLayout.LayoutParams(
      FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

    setContentView(root);
    mainHandler.postDelayed(watchDog, 1000L);
    if (currentUrl.isEmpty()) { showError("Stream indisponível."); return; }
    startPlayback();
  }

  private void startPlayback() {
    if (isFinishing() || isDestroyed()) return;
    bindCellularIfUnvalidated();
    errorBox.setVisibility(View.GONE);
    progressBar.setVisibility(View.VISIBLE);
    statusLabel.setText(tvId.isEmpty() ? "FILME HD" : "AO VIVO");
    stallSeconds = 0;
    releasePlayer();

    DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
      .setAllowCrossProtocolRedirects(true)
      .setConnectTimeoutMs(25000)
      .setReadTimeoutMs(25000)
      .setUserAgent("Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36");

    MediaSource src = currentUrl.toLowerCase(Locale.US).contains(".m3u8")
      ? new HlsMediaSource.Factory(http).setAllowChunklessPreparation(true)
          .setLoadErrorHandlingPolicy(new DefaultLoadErrorHandlingPolicy(5))
          .createMediaSource(MediaItem.fromUri(currentUrl))
      : new DefaultMediaSourceFactory(http)
          .setLoadErrorHandlingPolicy(new DefaultLoadErrorHandlingPolicy(5))
          .createMediaSource(MediaItem.fromUri(currentUrl));

    player = new ExoPlayer.Builder(this)
      .setLoadControl(new DefaultLoadControl.Builder().setBufferDurationsMs(6000, 20000, 1500, 3000).build())
      .build();
    playerView.setPlayer(player);

    player.addListener(new Player.Listener() {
      @Override
      public void onPlaybackStateChanged(int state) {
        progressBar.setVisibility(state == Player.STATE_BUFFERING ? View.VISIBLE : View.GONE);
        if (state == Player.STATE_READY) { stallSeconds = 0; liveRenewCount = 0; }
        if (state == Player.STATE_ENDED && !tvId.isEmpty()) renewMovTvAndPlay();
      }
      @Override
      public void onPlayerError(PlaybackException err) {
        if (err.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && player != null) {
          player.seekToDefaultPosition(); player.prepare(); player.setPlayWhenReady(true); return;
        }
        if (!tvId.isEmpty() && liveRenewCount < 50) { liveRenewCount++; renewMovTvAndPlay(); return; }
        showError("Sinal interrompido.\nToque em Tentar Novamente.");
      }
    });

    player.setMediaSource(src);
    player.prepare();
    player.setPlayWhenReady(true);
  }

  private void renewMovTvAndPlay() {
    if (renewing || tvId.isEmpty() || isFinishing() || isDestroyed()) return;
    renewing = true;
    errorBox.setVisibility(View.GONE);
    progressBar.setVisibility(View.VISIBLE);
    statusLabel.setText("A renovar sinal...");

    new Thread(() -> {
      String fresh = fetchFreshMovTvUrl(tvId);
      mainHandler.post(() -> {
        renewing = false;
        if (isFinishing() || isDestroyed()) return;
        if (fresh != null && !fresh.isEmpty()) {
          currentUrl = fresh.trim().replace(" ", "%20");
          startPlayback();
        } else {
          mainHandler.postDelayed(() -> {
            if (!isFinishing() && !isDestroyed() && liveRenewCount < 50) {
              liveRenewCount++; renewMovTvAndPlay();
            } else {
              showError("Não foi possível renovar o canal.");
            }
          }, 2500L);
        }
      });
    }).start();
  }

  private String fetchFreshMovTvUrl(String id) {
    HttpURLConnection conn = null;
    try {
      bindCellularIfUnvalidated();
      String ts = new SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(new Date());
      String msisdn = "871966285", did = "5eb18f22673e3ab3a60d169fc28cd0fb", secret = "mCotB+*f>SYyO@8Em";
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      byte[] d = md.digest((ts + "|" + secret + "|" + msisdn + "|" + did + "|android").getBytes(StandardCharsets.UTF_8));
      StringBuilder sig = new StringBuilder();
      for (byte b : d) sig.append(String.format("%02x", b));
      String u = "http://api.movtv.co.mz/partner/content/playTelevision?s=" + sig + "&t=" + ts
        + "&os=android&language=pt&msisdn=" + msisdn + "&did=" + did
        + "&clientType=Android&revision=179&languageCode=pt&countryCode=PT&tv_id=" + id;
      conn = (HttpURLConnection) new URL(u).openConnection();
      conn.setRequestMethod("GET");
      conn.setConnectTimeout(15000);
      conn.setReadTimeout(15000);
      conn.setRequestProperty("X-Api-Key", "bigzun.com");
      conn.setRequestProperty("Device-Id", did);
      conn.setRequestProperty("Accept", "application/json");
      InputStream is = conn.getResponseCode() < 400 ? conn.getInputStream() : conn.getErrorStream();
      if (is == null) return "";
      StringBuilder sb = new StringBuilder();
      try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
        String ln; while ((ln = br.readLine()) != null) sb.append(ln);
      }
      String body = sb.toString();
      try {
        JSONObject root = new JSONObject(body), data = root.optJSONObject("data");
        String[] ks = {"media_url","mediaUrl","m3u8","m3u8_url","stream","stream_url","streamUrl","play_url","url"};
        if (data != null) for (String k : ks) { String v = data.optString(k, "").trim(); if (!v.isEmpty()) return v; }
        for (String k : ks) { String v = root.optString(k, "").trim(); if (!v.isEmpty()) return v; }
      } catch (Exception ignored) {}
      Matcher m = Pattern.compile("https?://[^\"'\\s]+\\.m3u8[^\"'\\s]*", Pattern.CASE_INSENSITIVE).matcher(body.replace("\\/", "/"));
      if (m.find()) return m.group();
    } catch (Exception ignored) {
    } finally { if (conn != null) conn.disconnect(); }
    return "";
  }

  private void showError(String msg) { progressBar.setVisibility(View.GONE); errorText.setText(msg); errorBox.setVisibility(View.VISIBLE); }
  private void releasePlayer() { if (player != null) { player.release(); player = null; } }
  @Override protected void onStop() { super.onStop(); if (player != null) player.pause(); }
  @Override protected void onDestroy() { super.onDestroy(); mainHandler.removeCallbacks(watchDog); releasePlayer(); }
}
