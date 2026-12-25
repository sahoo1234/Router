package app.startwin.remote;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.hardware.*;
import android.os.Bundle;
import android.webkit.*;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity implements Receiver.Listener, SensorEventListener {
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
        /** Starts or stops the compass for the dish-pointing screen. */
        @JavascriptInterface
        public void compass(final boolean on, final double lat, final double lon) {
            runOnUiThread(() -> {
                SensorManager sm = (SensorManager) getSystemService(SENSOR_SERVICE);
                sm.unregisterListener(MainActivity.this);
                Sensor s = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
                if (!on) return;
                if (s == null) { js("onHeading(null)"); return; }
                // Magnetic north to true north at the chosen place.
                declination = new GeomagneticField((float) lat, (float) lon, 0, System.currentTimeMillis()).getDeclination();
                sm.registerListener(MainActivity.this, s, SensorManager.SENSOR_DELAY_UI);
            });
        }

        @JavascriptInterface
        public void call(final int id, final String method, final String a, final String b) {
            worker.execute(() -> {
                try {
                    reply(id, true, run(method, a, b));
                } catch (Receiver.Failure e) {
                    reply(id, false, e.status == -6 ? e.getMessage() : (Object) e.status);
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
            return r.model + " (" + r.platform + (r.useJson ? " J s" : " X s") + r.sat2ip + ")";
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
                streaming = true;
                startActivity(new Intent(this, PlayerActivity.class).setData(url));
                return true;
            }
            default: throw new Receiver.Failure("unknown", -1);
        }
    }

    private float declination;

    @Override public void onSensorChanged(SensorEvent e) {
        float[] matrix = new float[9], angles = new float[3];
        SensorManager.getRotationMatrixFromVector(matrix, e.values);
        SensorManager.getOrientation(matrix, angles);
        double heading = (Math.toDegrees(angles[0]) + declination + 360) % 360;
        js("onHeading(" + Math.round(heading) + ")");
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) { }

    @Override protected void onPause() {
        super.onPause();
        ((SensorManager) getSystemService(SENSOR_SERVICE)).unregisterListener(this);
    }

    private void js(String code) {
        runOnUiThread(() -> { if (web != null) web.evaluateJavascript(code, null); });
    }

    private void reply(int id, boolean ok, Object value) {
        js("onResult(" + id + "," + ok + "," + Json.write(value) + ")");
    }

    @Override public void changed(int type) { js("onReceiverEvent(" + type + ")"); }
    @Override public void lost(String why) { js("onReceiverEvent(-1," + Json.write(why) + ")"); }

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
