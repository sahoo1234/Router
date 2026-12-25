package app.startwin.remote;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.webkit.*;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity implements Receiver.Listener {
    private WebView web;
    private volatile Receiver receiver;
    private volatile boolean streaming;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return true; }
        });
        web.addJavascriptInterface(new Bridge(), "Native");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
    }

    private final class Bridge {
        @JavascriptInterface
        public void call(final int id, final String method, final String a, final String b) {
            worker.execute(() -> {
                try {
                    reply(id, true, run(method, a, b));
                } catch (Receiver.Failure e) {
                    reply(id, false, e.status);
                } catch (Exception e) {
                    reply(id, false, -1);
                }
            });
        }
    }

    private Object run(String method, String a, String b) throws Exception {
        if (method.equals("discover")) {
            WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            WifiManager.MulticastLock lock = wifi.createMulticastLock("discover");
            lock.acquire();
            try { return Receiver.discover(6000); } finally { lock.release(); }
        }
        if (method.equals("connect")) {
            if (receiver != null) receiver.close();
            Receiver r = new Receiver(this);
            r.connect(a, 20000);
            receiver = r;
            return r.model;
        }
        Receiver r = receiver;
        if (r == null) throw new Receiver.Failure("not connected", -1);
        switch (method) {
            case "channels": return r.channels();
            case "playing": return r.playing();
            case "tune": r.tune(a, b); return true;
            case "key": r.key(Integer.parseInt(a)); return true;
            case "power": r.power(); return true;
            case "watch": {
                Uri url = Uri.parse(r.streamUrl(a, b));
                String scheme = url.getScheme();
                if (scheme == null || !(scheme.equals("rtsp") || scheme.equals("http")))
                    throw new Receiver.Failure("bad stream address", -4);
                Intent view = new Intent(Intent.ACTION_VIEW);
                view.setDataAndType(url, "video/*");
                streaming = true;
                try { startActivity(view); }
                catch (android.content.ActivityNotFoundException e) { throw new Receiver.Failure("no player", -5); }
                return true;
            }
            default: throw new Receiver.Failure("unknown", -1);
        }
    }

    private void js(String code) {
        runOnUiThread(() -> { if (web != null) web.evaluateJavascript(code, null); });
    }

    private void reply(int id, boolean ok, Object value) {
        js("onResult(" + id + "," + ok + "," + Json.write(value) + ")");
    }

    @Override public void changed(int type) { js("onReceiverEvent(" + type + ")"); }
    @Override public void lost() { js("onReceiverEvent(-1)"); }

    @Override protected void onResume() {
        super.onResume();
        if (streaming) {
            streaming = false;
            worker.execute(() -> {
                try { if (receiver != null) receiver.stopStream(); } catch (Exception ignored) { }
            });
        }
    }

    @Override protected void onDestroy() {
        if (receiver != null) receiver.close();
        worker.shutdownNow();
        web.destroy();
        web = null;
        super.onDestroy();
    }
}
