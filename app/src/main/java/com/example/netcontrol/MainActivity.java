package com.example.netcontrol;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.RouteInfo;
import android.net.http.SslError;
import android.os.Bundle;
import android.view.View;
import android.webkit.HttpAuthHandler;
import android.webkit.SslErrorHandler;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.*;

import java.net.ConnectException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private LinearLayout root;
    private WebView web;
    private boolean atHome;
    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("app", MODE_PRIVATE);
        showHome();
    }

    private void showHome() {
        web = null;
        newScreen();
        atHome = true;
        button("⚙️ إعدادات الراوتر", v -> openRouter());
        text("اختصارات ZTE H188A (سجل دخول وهو يكمل لوحده)");
        button("📶 تغيير واي فاي 2.4GHz", v -> openWifi(0));
        button("📶 تغيير واي فاي 5GHz", v -> openWifi(2));
        button("🔄 إعادة تشغيل الراوتر", v -> openRouter("Management & Diagnosis", "System Management", "Device Management"));
        button("🚫 حظر جهاز", v -> openRouter("Local Network", "WLAN", "WLAN Advanced"));
        button("📈 حالة وسرعة خط DSL", v -> openRouter("Internet", "Status", "DSL"));
        button("📱 الأجهزة المتصلة", v -> scan());
        button("ℹ️ معلومات الشبكة", v -> info());
        button("⏱️ اختبار سرعة الاستجابة (Ping)", v -> ping());
        button("🔑 توليد باسورد قوي", v -> password());
        button("✏️ تغيير عنوان الراوتر", v -> editAddress());
    }

    private void newScreen() {
        atHome = false;
        ScrollView scroll = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setPadding(32, 32, 32, 32);
        scroll.addView(root);
        setContentView(scroll);
    }

    private void button(String label, View.OnClickListener action) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(18);
        b.setOnClickListener(action);
        root.addView(b);
    }

    private TextView text(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(16);
        t.setPadding(0, 20, 0, 20);
        root.addView(t);
        return t;
    }

    private LinkProperties link() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        Network n = cm.getActiveNetwork();
        return n == null ? null : cm.getLinkProperties(n);
    }

    private String gateway() {
        LinkProperties lp = link();
        if (lp != null) {
            for (RouteInfo r : lp.getRoutes()) {
                if (r.isDefaultRoute() && r.getGateway() instanceof Inet4Address) {
                    return r.getGateway().getHostAddress();
                }
            }
        }
        return "192.168.1.1";
    }

    private String myIp() {
        LinkProperties lp = link();
        if (lp != null) {
            for (LinkAddress a : lp.getLinkAddresses()) {
                if (a.getAddress() instanceof Inet4Address) return a.getAddress().getHostAddress();
            }
        }
        return null;
    }

    private String routerHost() {
        String saved = prefs.getString("host", "");
        return saved.isEmpty() ? gateway() : saved;
    }

    private void openRouter(String... path) {
        atHome = false;
        final String host = routerHost();
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setBuiltInZoomControls(true);
        web.getSettings().setDisplayZoomControls(false);
        web.getSettings().setUseWideViewPort(true);
        web.getSettings().setLoadWithOverviewMode(true);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedSslError(WebView v, SslErrorHandler h, SslError e) {
                if (!host.equals(android.net.Uri.parse(e.getUrl()).getHost())) {
                    h.cancel();
                    return;
                }
                new AlertDialog.Builder(MainActivity.this)
                    .setMessage("شهادة الراوتر غير موثقة. تكمل لو انت على شبكتك فقط.")
                    .setPositiveButton("كمل", (d, w) -> h.proceed())
                    .setNegativeButton("إلغاء", (d, w) -> h.cancel())
                    .setOnCancelListener(d -> h.cancel())
                    .show();
            }

            @Override
            public void onReceivedHttpAuthRequest(WebView v, HttpAuthHandler h, String authHost, String realm) {
                LinearLayout box = new LinearLayout(MainActivity.this);
                box.setOrientation(LinearLayout.VERTICAL);
                EditText user = new EditText(MainActivity.this);
                user.setHint("اسم المستخدم");
                EditText pass = new EditText(MainActivity.this);
                pass.setHint("الباسورد");
                pass.setInputType(129);
                box.addView(user);
                box.addView(pass);
                new AlertDialog.Builder(MainActivity.this)
                    .setTitle("دخول الراوتر")
                    .setView(box)
                    .setPositiveButton("دخول", (d, w) -> h.proceed(user.getText().toString(), pass.getText().toString()))
                    .setNegativeButton("إلغاء", (d, w) -> h.cancel())
                    .setOnCancelListener(d -> h.cancel())
                    .show();
            }
        });
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        Button copy = new Button(this);
        copy.setText("📋 انسخ تركيب الصفحة (للمطور)");
        copy.setOnClickListener(v -> copyStructure());
        page.addView(copy);
        page.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(page);
        web.loadUrl("http://" + host);
        if (path.length > 0) follow(web, host, path, 0, 0);
    }

    // Clicks menu entries by their visible text, one per second, waiting through the login page.
    private void follow(WebView target, String host, String[] path, int step, int tries) {
        if (step >= path.length) return;
        if (web != target) return;
        if (tries > 90 || (step > 0 && tries > 8)) {
            Toast.makeText(this, "كمل من القائمة: " + String.join(" > ", path), Toast.LENGTH_LONG).show();
            return;
        }
        target.postDelayed(() -> {
            if (web != target) return;
            if (target.getUrl() == null || !host.equals(android.net.Uri.parse(target.getUrl()).getHost())) return;
            String js = "(function(want){"
                + "var all=document.querySelectorAll('a,span,li,div,td,p,h1,h2,h3');"
                + "for(var i=all.length-1;i>=0;i--){var e=all[i];"
                + "if(e.getClientRects().length&&(e.textContent||'').trim().toLowerCase()===want){e.click();return true;}}"
                + "return false;})(" + org.json.JSONObject.quote(path[step].toLowerCase(Locale.ROOT)) + ")";
            target.evaluateJavascript(js, done -> {
                if ("true".equals(done)) follow(target, host, path, step + 1, 0);
                else follow(target, host, path, step, tries + 1);
            });
        }, 1000);
    }

    // Native Wi-Fi screen: the router page stays underneath and is driven by its element ids (ZTE H188A).
    private void openWifi(int index) {
        openRouter();
        final WebView target = web;
        Toast.makeText(this, "سجل دخول لو طلب، واستنى الشاشة تظهر", Toast.LENGTH_LONG).show();
        reachWifi(target, index, 0);
    }

    private static final String SEEN =
        "function seen(id){var e=document.getElementById(id);return e&&e.getClientRects().length?e:null;}";

    private void reachWifi(WebView target, int index, int tries) {
        if (web != target) return;
        if (tries > 60) {
            Toast.makeText(this, "معرفتش أوصل لإعدادات الواي فاي، كمل من الصفحة", Toast.LENGTH_LONG).show();
            return;
        }
        String js = "(function(i){" + SEEN
            + "var f=seen('ESSID:'+i);if(f)return f.value;"
            + "var ids=['instName_WLANSSIDConf:'+i,'WLANSSIDConfBar','wlanConfig','localnet'];"
            + "for(var k=0;k<ids.length;k++){var e=seen(ids[k]);if(e){e.click();break;}}"
            + "return null;})(" + index + ")";
        target.postDelayed(() -> {
            if (web != target) return;
            target.evaluateJavascript(js, result -> {
                if (web != target) return;
                if (result == null || result.equals("null")) {
                    reachWifi(target, index, tries + 1);
                    return;
                }
                try {
                    wifiForm(target, index, (String) new org.json.JSONTokener(result).nextValue());
                } catch (Exception e) {
                    reachWifi(target, index, tries + 1);
                }
            });
        }, 2000);
    }

    private void wifiForm(WebView target, int index, String currentName) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        form.setPadding(32, 32, 32, 32);
        form.setBackgroundColor(0xFFFFFFFF);
        form.setClickable(true);

        TextView title = new TextView(this);
        title.setText(index == 0 ? "واي فاي 2.4GHz" : "واي فاي 5GHz");
        title.setTextSize(22);
        EditText name = new EditText(this);
        name.setHint("اسم الشبكة");
        name.setSingleLine(true);
        name.setText(currentName);
        EditText pass = new EditText(this);
        pass.setHint("باسورد جديد (سيبه فاضي لو مش هتغيره)");
        pass.setInputType(129);
        CheckBox show = new CheckBox(this);
        show.setText("إظهار الباسورد");
        show.setOnCheckedChangeListener((b, on) -> pass.setInputType(on ? 145 : 129));
        Button save = new Button(this);
        save.setText("💾 حفظ");
        save.setTextSize(18);

        form.addView(title);
        form.addView(name);
        form.addView(pass);
        form.addView(show);
        form.addView(save);
        addContentView(form, new android.view.ViewGroup.LayoutParams(-1, -1));

        save.setOnClickListener(v -> {
            String n = name.getText().toString();
            String k = pass.getText().toString();
            if (n.isEmpty() || n.length() > 32) {
                name.setError("من 1 إلى 32 حرف");
                return;
            }
            if (!k.isEmpty() && !k.matches("[\\x20-\\x7E]{8,63}")) {
                pass.setError("من 8 إلى 63 حرف إنجليزي أو أرقام أو رموز");
                return;
            }
            new AlertDialog.Builder(this)
                .setMessage("هتحفظ التغيير؟ ممكن الموبايل يفصل من الواي فاي وتحتاج تتصل تاني.")
                .setPositiveButton("حفظ", (d, w) -> saveWifi(target, index, n, k, form))
                .setNegativeButton("إلغاء", null)
                .show();
        });
    }

    private void saveWifi(WebView target, int index, String name, String pass, View form) {
        if (web != target) return;
        String js = "(function(i,n,k){" + SEEN
            + "function put(e,v){e.focus();e.value=v;['input','keyup','change','blur'].forEach(function(t){"
            + "e.dispatchEvent(new Event(t,{bubbles:true}));});}"
            + "var s=seen('ESSID:'+i),b=seen('Btn_apply_WLANSSIDConf:'+i);if(!s||!b)return false;"
            + "if(k){var p=document.getElementById('KeyPassphrase:'+i);if(!p)return false;put(p,k);"
            + "var f=seen('FakePasKeyPassphrase:'+i);if(f)put(f,k);}"
            + "put(s,n);b.click();return true;})(" + index + ","
            + org.json.JSONObject.quote(name) + "," + org.json.JSONObject.quote(pass) + ")";
        target.evaluateJavascript(js, done -> {
            ((android.view.ViewGroup) form.getParent()).removeView(form);
            Toast.makeText(this, "true".equals(done)
                ? "اتبعت للراوتر. اتأكد من الصفحة إنه اتحفظ"
                : "محصلش حفظ، عدل من الصفحة", Toast.LENGTH_LONG).show();
        });
    }

    // Field names only: typed values are never read, so passwords and the Wi-Fi name stay on the phone.
    private void copyStructure() {
        if (web == null) return;
        String js = "(function(){var out=[];function walk(d){"
            + "d.querySelectorAll('input,select,textarea,button,a[id],h1,h2').forEach(function(e){"
            + "if(!e.getClientRects().length)return;"
            + "var t=e.tagName.toLowerCase();var line=t+' id='+e.id+' type='+(e.type||'');"
            + "if(t==='button'||t==='a'||t==='h1'||t==='h2')line+=' text='+(e.textContent||'').trim().slice(0,40);"
            + "if(t==='input'&&(e.type==='button'||e.type==='submit'))line+=' text='+e.value;"
            + "out.push(line);});"
            + "d.querySelectorAll('iframe,frame').forEach(function(f){try{walk(f.contentDocument);}catch(x){}});}"
            + "walk(document);return out.join('\\n');})()";
        web.evaluateJavascript(js, result -> {
            try {
                String text = (String) new org.json.JSONTokener(result).nextValue();
                if (text.length() > 6000) text = text.substring(0, 6000);
                ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                    .setPrimaryClip(ClipData.newPlainText("page", text));
                Toast.makeText(this, "اتنسخ، الصقه في الشات", Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                Toast.makeText(this, "معرفتش أقرا الصفحة", Toast.LENGTH_LONG).show();
            }
        });
    }

    private void scan() {
        newScreen();
        String ip = myIp();
        if (ip == null) {
            text("اتصل بالواي فاي الأول");
            button("رجوع", v -> showHome());
            return;
        }
        TextView status = text("جاري الفحص...");
        button("رجوع", v -> showHome());
        final LinearLayout screen = root;
        final String prefix = ip.substring(0, ip.lastIndexOf('.') + 1);
        final String gw = gateway();
        new Thread(() -> {
            ExecutorService pool = Executors.newFixedThreadPool(40);
            List<String> found = Collections.synchronizedList(new ArrayList<>());
            for (int i = 1; i < 255; i++) {
                final String target = prefix + i;
                pool.execute(() -> { if (alive(target)) found.add(target); });
            }
            pool.shutdown();
            try { pool.awaitTermination(3, TimeUnit.MINUTES); } catch (InterruptedException ignored) { }
            runOnUiThread(() -> {
                if (root != screen) return;
                found.sort(Comparator.comparingInt(s -> Integer.parseInt(s.substring(s.lastIndexOf('.') + 1))));
                status.setText("عدد الأجهزة اللي ردت: " + found.size() + "\nاضغط على جهاز عشان تسميه");
                for (String d : found) {
                    String name = prefs.getString("name_" + d, d.equals(gw) ? "الراوتر" : d.equals(ip) ? "موبايلك" : "جهاز غير معروف");
                    button(name + "\n" + d, v -> rename(d));
                }
            });
        }).start();
    }

    private boolean alive(String host) {
        try {
            if (InetAddress.getByName(host).isReachable(700)) return true;
        } catch (Exception ignored) { }
        for (int port : new int[]{80, 443, 445, 62078}) {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(host, port), 300);
                return true;
            } catch (ConnectException e) {
                if (String.valueOf(e.getMessage()).contains("ECONNREFUSED")) return true;
            } catch (Exception ignored) { }
        }
        return false;
    }

    private void rename(String ip) {
        EditText input = new EditText(this);
        new AlertDialog.Builder(this).setTitle("اسم الجهاز " + ip).setView(input)
            .setPositiveButton("حفظ", (d, w) -> {
                prefs.edit().putString("name_" + ip, input.getText().toString()).apply();
                scan();
            }).show();
    }

    private void info() {
        newScreen();
        LinkProperties lp = link();
        StringBuilder dns = new StringBuilder();
        if (lp != null) for (InetAddress a : lp.getDnsServers()) dns.append("\n").append(a.getHostAddress());
        text("عنوان موبايلك: " + myIp() + "\nعنوان الراوتر: " + gateway() + "\nDNS:" + dns);
        button("رجوع", v -> showHome());
    }

    private void ping() {
        newScreen();
        TextView out = text("جاري القياس...");
        button("رجوع", v -> showHome());
        final String gw = routerHost();
        new Thread(() -> {
            String result = "الراوتر: " + time(gw, 80) + "\nالإنترنت: " + time("1.1.1.1", 443);
            runOnUiThread(() -> out.setText(result));
        }).start();
    }

    private String time(String host, int port) {
        long start = System.nanoTime();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), 3000);
            return (System.nanoTime() - start) / 1000000 + " ms";
        } catch (Exception e) {
            return "مفيش رد";
        }
    }

    private void password() {
        String chars = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789@#$%";
        SecureRandom r = new SecureRandom();
        StringBuilder p = new StringBuilder();
        for (int i = 0; i < 16; i++) p.append(chars.charAt(r.nextInt(chars.length())));
        new AlertDialog.Builder(this).setTitle("باسورد جديد").setMessage(p)
            .setPositiveButton("نسخ", (d, w) -> ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                .setPrimaryClip(ClipData.newPlainText("password", p)))
            .setNegativeButton("إغلاق", null).show();
    }

    private void editAddress() {
        EditText input = new EditText(this);
        input.setText(routerHost());
        new AlertDialog.Builder(this).setTitle("عنوان الراوتر (فاضي = تلقائي)").setView(input)
            .setPositiveButton("حفظ", (d, w) ->
                prefs.edit().putString("host", input.getText().toString().trim()).apply())
            .show();
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else if (!atHome) showHome();
        else super.onBackPressed();
    }
}
