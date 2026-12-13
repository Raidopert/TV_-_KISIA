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
            }
        });
        // Кнопка BACK пульта → приложение обрабатывает: JS keydown Back/GoBack
        web.setFocusable(true);
        web.setFocusableInTouchMode(false);
        web.requestFocus();

        web.loadUrl("http://127.0.0.1:" + port + "/");
    }

    private View fullscreenView;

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
