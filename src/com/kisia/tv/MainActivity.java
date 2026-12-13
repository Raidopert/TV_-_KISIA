package com.kisia.tv;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/**
 * «Видеопросмотр Шоу Екатерины Леопольдовны» — Android TV оболочка.
 * WebView грузит приложение со встроенного LeoSearch-сервера (127.0.0.1:port).
 * Сервер раздаёт и API (/api/torrents, /api/rutube/*), и TorrServer-ретрансляцию (/torr/*),
 * поэтому всё приложение живёт на одном origin — CORS-проблем нет.
 */
public class MainActivity extends Activity {

    private static final String TAG = "KISIA-TV";
    private WebView web;
    private LeoSearchServer server;

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Не гасить экран во время просмотра
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED);

        server = new LeoSearchServer(this);
        server.start();
        int port = server.getPort();

        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setAllowFileAccess(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }
        // === ТВ-экран на весь экран ===
        // На ТВ density 2.0 → viewport всего ~960px, дизайн шире → обрезание.
        // 1) meta viewport width=1280 в index.html задаёт макет 1280 CSS px.
        // 2) LOAD_DISPLAY_WIDTH... нет: используем overview — WebView сам отмасштабирует
        //    макет 1280 на весь физический экран (1920 и т.д.).
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        // Фиксируем системный масштаб шрифтов/плотности, чтобы вёрстка не плыла:
        s.setTextZoom(100);
        // На случай ТВ, где WebView всё же даёт узкий viewport — принудительно задаём окно 1280:
        web.setInitialScale(0);
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onShowCustomView(View view, CustomViewCallback cb) {
                // fullscreen video
                fullscreenView = view;
                web.setVisibility(View.GONE);
                ((android.view.ViewGroup) getWindow().getDecorView()).addView(view);
            }
            @Override public void onHideCustomView() {
                if (fullscreenView != null) {
                    ((android.view.ViewGroup) getWindow().getDecorView()).removeView(fullscreenView);
                    fullscreenView = null;
                }
                web.setVisibility(View.VISIBLE);
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                // Внешние ссылки (сайты шоу) открываются в том же WebView (белый список задан в приложении)
                return false;
            }
            @Override public void onPageFinished(WebView view, String url) {
                // Прячем фокус по умолчанию, пусть приложение само расставляет
                view.requestFocus();
                // Защита от узкого viewport на ТВ: если макет шире окна — растягиваем <html> на 100%
                view.evaluateJavascript(
                    "try{var w=window.innerWidth,h=window.innerHeight;" +
                    "document.documentElement.style.overflowX='hidden';" +
                    "if(document.body && document.body.scrollWidth > w + 4){" +
                    " document.body.style.zoom = w/1280;" +
                    "}}" +
                    "catch(e){}()", null);
            }
        });
        // Кнопка BACK пульта → приложение обрабатывает: JS keydown Back/GoBack
        web.setFocusable(true);
        web.setFocusableInTouchMode(false);
        web.requestFocus();

        web.loadUrl("http://127.0.0.1:" + port + "/");
    }

    private View fullscreenView;

    @Override protected void onResume() {
        super.onResume();
        hideSystemBars();
        web.resumeTimers();
    }

    /** Immersive: прячем статус- и навигационную панели — ТВ-экран весь наш. */
    private void hideSystemBars() {
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override protected void onDestroy() {
        if (server != null) server.stop();
        if (web != null) web.destroy();
        super.onDestroy();
    }

    // Кнопки пульта → события клавиатуры (стрелки/BACK/SPACE обрабатывает приложение)
    // DPAD_CENTER/ENTER НЕ перехватываем: WebView сам кликает сфокусированный элемент.
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int k = event.getKeyCode();
            if (k == KeyEvent.KEYCODE_BACK) {
                dispatchKeyToWeb("Backspace");
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_UP) { dispatchKeyToWeb("ArrowUp"); return true; }
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) { dispatchKeyToWeb("ArrowDown"); return true; }
            if (k == KeyEvent.KEYCODE_DPAD_LEFT) { dispatchKeyToWeb("ArrowLeft"); return true; }
            if (k == KeyEvent.KEYCODE_DPAD_RIGHT) { dispatchKeyToWeb("ArrowRight"); return true; }
            if (k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || k == KeyEvent.KEYCODE_MEDIA_PAUSE || k == KeyEvent.KEYCODE_MEDIA_PLAY) {
                dispatchKeyToWeb(" ");
                return true;
            }
            if (k == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || k == KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD) {
                seekForward();
                return true;
            }
            if (k == KeyEvent.KEYCODE_MEDIA_REWIND || k == KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD) {
                seekBackward();
                return true;
            }
            // Прочие кнопки (цветные, субтитры) — можно добавить позже
        }
        return super.dispatchKeyEvent(event);
    }

    private void seekForward() {
        web.evaluateJavascript("try{const v=document.querySelector('video');if(v){v.currentTime=Math.min(v.currentTime+30,v.duration||1e9)}}catch(e){}", null);
    }

    private void seekBackward() {
        web.evaluateJavascript("try{const v=document.querySelector('video');if(v){v.currentTime=Math.max(v.currentTime-30,0)}}catch(e){}", null);
    }

    private void dispatchKeyToWeb(String key) {
        web.evaluateJavascript("try{document.dispatchEvent(new KeyboardEvent('keydown',{key:'" + key + "'}))}catch(e){}", null);
    }
}
