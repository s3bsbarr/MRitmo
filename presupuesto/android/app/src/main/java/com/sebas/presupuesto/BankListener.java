package com.sebas.presupuesto;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MPresupuesto 1.2 · Lee las notificaciones de las apps de tus bancos y de los SMS de
 * bancos, guarda las que hablan de plata y las sube a Supabase (fin_capture_add) con
 * la llave de este celular. La app (o Claude) las interpreta después y te pregunta
 * qué fue cada una. No toca nada más: el resto de notificaciones se ignoran.
 */
public class BankListener extends NotificationListenerService {

    static final String PREFS = "mp_capture";
    static final String CHANNEL = "mp_captura";

    /** Apps de bancos por nombre de paquete (contiene). */
    private static final String[] BANKS = {"bancodebogota", "nequi", "binance", "bancolombia", "todo1", "davivienda", "daviplata"};
    /** Apps de mensajes: solo cuentan si el SMS menciona un banco. */
    private static final String[] SMS = {"com.samsung.android.messaging", "com.google.android.apps.messaging", "com.android.mms"};
    /** 1.2.4: Google Wallet / Google Pay avisa cada pago con tarjeta. Basta con que traiga un valor. */
    private static final String WALLET = "com.google.android.apps.walletnfcrel";
    /** En algunos celulares el aviso de pago con el celular lo pone Google Play services: solo si nombra una tarjeta. */
    private static final String GMS = "com.google.android.gms";
    private static final Pattern CARD = Pattern.compile("(?i)(visa|mastercard|master card|amex|tarjeta|card|d[eé]bito|cr[eé]dito|••|\\*{2,})");
    private static final Pattern SMS_BANK = Pattern.compile("(?i)(banco ?de ?bogot|bdb|bancolombia|nequi|binance)");
    private static final Pattern MONEY = Pattern.compile("(?i)(\\$\\s?[0-9]|\\bcop\\s?[0-9]|[0-9][0-9.,]*\\s?(usdt|usdc|usd|cop)\\b|\\b(usdt|usdc|usd)\\s?[0-9]|\\b[0-9]{1,3}([.,][0-9]{3})+\\b|\\b(monto|valor|por)\\s*:?\\s*[0-9]{4,9}\\b)");
    private static final Pattern AMOUNT = Pattern.compile("(?i)(\\$\\s?[0-9][0-9.,]*|[0-9][0-9.,]*\\s?(usdt|usdc|usd)\\b|\\b[0-9]{1,3}([.,][0-9]{3})+\\b|(?<=monto|valor|por)\\s*:?\\s*[0-9]{4,9}\\b)");
    private static final Pattern WORDS = Pattern.compile("(?i)(compr|pag|retir|transf|envi|recib|abono|consign|d[eé]bito|cargo|cobro|dep[oó]sit|avance|movimiento|recarg|lleg|bre-?b|payment|paid|received|sent)");

    /** 1.2.3: deja rastro de si Android tiene el lector conectado (Samsung a veces lo apaga). */
    @Override
    public void onListenerConnected() {
        diag(this, "connected_at", iso(System.currentTimeMillis()));
        pushDiagAsync(this);
    }

    @Override
    public void onListenerDisconnected() {
        diag(this, "disconnected_at", iso(System.currentTimeMillis()));
        pushDiagAsync(this);
        try {
            requestRebind(new ComponentName(this, BankListener.class));
        } catch (Throwable ignored) {
        }
    }

    static void diag(Context ctx, String k, String v) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("diag_" + k, v).apply();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            handle(sbn);
        } catch (Throwable ignored) {
            // Nunca tumbar el servicio por una notificación rara.
        }
    }

    private void handle(StatusBarNotification sbn) throws Exception {
        String pkg = sbn.getPackageName();
        if (pkg == null || pkg.equals(getPackageName())) return;
        String lower = pkg.toLowerCase(Locale.ROOT);
        boolean bank = false;
        for (String b : BANKS) if (lower.contains(b)) { bank = true; break; }
        boolean sms = false;
        for (String s : SMS) if (lower.equals(s)) { sms = true; break; }
        boolean wallet = lower.equals(WALLET);
        boolean gms = lower.equals(GMS);
        if (!bank && !sms && !wallet && !gms) {
            otherMoney(sbn, lower);
            return;
        }

        Notification n = sbn.getNotification();
        if (n == null) return;
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        Bundle ex = n.extras;
        if (ex == null) return;
        String title = str(ex.getCharSequence(Notification.EXTRA_TITLE));
        String text = str(ex.getCharSequence(Notification.EXTRA_BIG_TEXT));
        if (text.isEmpty()) text = str(ex.getCharSequence(Notification.EXTRA_TEXT));
        CharSequence[] lines = ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        if (text.isEmpty() && lines != null && lines.length > 0) text = str(lines[lines.length - 1]);
        String all = (title + " " + text).trim();
        if (all.isEmpty()) return;
        if (sms && !SMS_BANK.matcher(all).find()) return;
        // Google Play services pone muchos avisos que no son pagos: solo cuenta si trae valor y tarjeta.
        if (gms && !(MONEY.matcher(all).find() && CARD.matcher(all).find())) return;
        // 1.2.3: qué fue lo último que llegó de un banco y qué pasó con eso (sin guardar el texto).
        diag(this, "seen_at", iso(sbn.getPostTime()));
        diag(this, "seen_app", appName(lower, sms));
        if (!MONEY.matcher(all).find()) { diag(this, "skip", "sin_valor"); pushDiagAsync(this); return; }
        // El aviso de Google Pay es "Comercio · $12.000 con Visa ••1234": no trae palabra de pago, pero siempre es un pago.
        if (!wallet && !gms && !WORDS.matcher(all).find()) { diag(this, "skip", "sin_palabra"); pushDiagAsync(this); return; }

        // Los bancos a veces repiten la misma notificación al actualizarla.
        String key = sha1(pkg + "|" + all);
        SharedPreferences p = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String seen = p.getString("seen", "");
        if (seen.contains(key)) { diag(this, "skip", "repetido"); pushDiagAsync(this); return; }
        String nextSeen = key + "," + seen;
        if (nextSeen.length() > 41 * 300) nextSeen = nextSeen.substring(0, 41 * 300);

        String app = appName(lower, sms);
        JSONObject item = new JSONObject();
        item.put("cap_key", key);
        item.put("pkg", pkg);
        item.put("app", app);
        item.put("title", title);
        item.put("text", text);
        item.put("posted_at", iso(sbn.getPostTime()));

        synchronized (BankListener.class) {
            JSONArray q = new JSONArray(p.getString("queue", "[]"));
            q.put(item);
            // Guardar como mucho las últimas 200 si no hay red por mucho tiempo.
            if (q.length() > 200) {
                JSONArray trimmed = new JSONArray();
                for (int i = q.length() - 200; i < q.length(); i++) trimmed.put(q.get(i));
                q = trimmed;
            }
            p.edit().putString("queue", q.toString()).putString("seen", nextSeen).apply();
        }
        diag(this, "skip", "guardado");
        ask(app, all);
        flushAsync(this);
    }

    /**
     * 1.2.4: si una app que no está en la lista avisa algo con plata y palabra de pago, se anota solo
     * el nombre del paquete (nunca el texto). Así se ve si el banco avisa desde otra app.
     */
    private void otherMoney(StatusBarNotification sbn, String lower) {
        if (lower.startsWith("com.android.") || lower.equals("android")) return;
        Notification n = sbn.getNotification();
        if (n == null || n.extras == null) return;
        String all = (str(n.extras.getCharSequence(Notification.EXTRA_TITLE)) + " "
                + str(n.extras.getCharSequence(Notification.EXTRA_TEXT))).trim();
        if (all.isEmpty() || !MONEY.matcher(all).find() || !WORDS.matcher(all).find()) return;
        diag(this, "other_pkg", lower.length() > 80 ? lower.substring(0, 80) : lower);
        diag(this, "other_at", iso(sbn.getPostTime()));
        pushDiagAsync(this);
    }

    static final String[] DIAG_KEYS = {"connected_at", "disconnected_at", "seen_at", "seen_app", "skip", "reply", "reply_at", "other_pkg", "other_at"};
    private static long lastPush = 0;

    /**
     * 1.2.4: el propio lector sube su rastro (fin_capture_diag) sin esperar a que abras la app.
     * Como mucho una vez cada 20 segundos.
     */
    static void pushDiagAsync(Context ctx) {
        final Context app = ctx.getApplicationContext();
        long now = System.currentTimeMillis();
        synchronized (BankListener.class) {
            if (now - lastPush < 20000) return;
            lastPush = now;
        }
        new Thread(() -> pushDiag(app)).start();
    }

    static void pushDiag(Context ctx) {
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String secret = p.getString("secret", "");
            String url = p.getString("url", "");
            String key = p.getString("key", "");
            if (secret.isEmpty() || url.isEmpty() || key.isEmpty()) return;
            JSONObject d = new JSONObject();
            for (String k : DIAG_KEYS) {
                String v = p.getString("diag_" + k, null);
                if (v != null) d.put(k, v);
            }
            try {
                d.put("v", ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName);
            } catch (Exception ignored) {
            }
            d.put("queued", new JSONArray(p.getString("queue", "[]")).length());
            d.put("native_at", iso(System.currentTimeMillis()));
            JSONObject body = new JSONObject();
            body.put("p_secret", secret);
            body.put("p_diag", d);
            HttpURLConnection c = (HttpURLConnection) new URL(url + "/rest/v1/rpc/fin_capture_diag").openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(15000);
            c.setReadTimeout(15000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("apikey", key);
            c.setRequestProperty("Authorization", "Bearer " + key);
            try (OutputStream os = c.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            c.getResponseCode();
            c.disconnect();
        } catch (Throwable ignored) {
            // Sin red: se sube con el próximo aviso.
        }
    }

    /** "¿Qué fue esto?": abre MPresupuesto para clasificarlo. */
    private void ask(String app, String all) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "Movimientos detectados", NotificationManager.IMPORTANCE_DEFAULT);
                ch.setDescription("Te pregunta qué fue cada gasto o ingreso que avisa tu banco");
                nm.createNotificationChannel(ch);
            }
            Matcher m = AMOUNT.matcher(all);
            String amount = m.find() ? m.group(1).replaceAll("^[:\\s]+", "").trim() : "";
            Intent open = getPackageManager().getLaunchIntentForPackage(getPackageName());
            if (open == null) return;
            open.putExtra("from", "captura");
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, 7001, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
            b.setSmallIcon(getApplicationInfo().icon)
                    .setContentTitle(amount.isEmpty() ? "Movimiento en " + app : amount + " en " + app)
                    .setContentText("¿Qué fue esto? Toca para clasificarlo.")
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            nm.notify(7001, b.build());
        } catch (Throwable ignored) {
            // Sin permiso de notificaciones: la captura igual queda guardada.
        }
    }

    /** Sube lo que esté en cola. Si falla, queda para la próxima. */
    static void flushAsync(Context ctx) {
        final Context app = ctx.getApplicationContext();
        new Thread(() -> flush(app)).start();
    }

    static synchronized int flush(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String secret = p.getString("secret", "");
        String url = p.getString("url", "");
        String key = p.getString("key", "");
        if (secret.isEmpty() || url.isEmpty() || key.isEmpty()) return 0;
        JSONArray q;
        try {
            q = new JSONArray(p.getString("queue", "[]"));
        } catch (Exception e) {
            p.edit().putString("queue", "[]").apply();
            return 0;
        }
        if (q.length() == 0) return 0;
        int sent = 0;
        try {
            // De a 50, que es lo que acepta el servidor por llamada.
            while (q.length() > 0) {
                JSONArray batch = new JSONArray();
                for (int i = 0; i < q.length() && i < 50; i++) batch.put(q.get(i));
                JSONObject body = new JSONObject();
                body.put("p_secret", secret);
                body.put("p_items", batch);
                HttpURLConnection c = (HttpURLConnection) new URL(url + "/rest/v1/rpc/fin_capture_add").openConnection();
                c.setRequestMethod("POST");
                c.setConnectTimeout(15000);
                c.setReadTimeout(15000);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                c.setRequestProperty("apikey", key);
                c.setRequestProperty("Authorization", "Bearer " + key);
                try (OutputStream os = c.getOutputStream()) {
                    os.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
                int code = c.getResponseCode();
                String reply = "";
                if (code >= 200 && code < 300) {
                    try (java.io.InputStream in = c.getInputStream()) {
                        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
                        byte[] chunk = new byte[256];
                        int r;
                        while ((r = in.read(chunk)) > 0 && buf.size() < 1024) buf.write(chunk, 0, r);
                        reply = buf.toString("UTF-8").trim();
                    } catch (Exception ignored) {
                    }
                }
                c.disconnect();
                diag(ctx, "reply", code + ":" + (reply.length() > 12 ? reply.substring(0, 12) : reply));
                diag(ctx, "reply_at", iso(System.currentTimeMillis()));
                pushDiagAsync(ctx);
                if (code < 200 || code >= 300) break;
                // 1.2.2: -1 = el servidor no reconoce la llave de este celular. Los avisos se quedan en cola
                // hasta que la app vuelva a subir la llave (antes se perdían).
                if ("-1".equals(reply)) break;
                JSONArray rest = new JSONArray();
                for (int i = batch.length(); i < q.length(); i++) rest.put(q.get(i));
                q = rest;
                sent += batch.length();
                p.edit().putString("queue", q.toString()).apply();
            }
        } catch (Exception ignored) {
            // Sin red: queda en cola.
        }
        return sent;
    }

    private static String appName(String lower, boolean sms) {
        if (sms) return "SMS";
        if (lower.equals(WALLET) || lower.equals(GMS)) return "Google Pay";
        if (lower.contains("bancodebogota")) return "Banco de Bogotá";
        if (lower.contains("nequi")) return "Nequi";
        if (lower.contains("binance")) return "Binance";
        if (lower.contains("bancolombia") || lower.contains("todo1")) return "Bancolombia";
        if (lower.contains("daviplata")) return "Daviplata";
        if (lower.contains("davivienda")) return "Davivienda";
        return "Banco";
    }

    private static String str(CharSequence cs) {
        return cs == null ? "" : cs.toString().replaceAll("\\s+", " ").trim();
    }

    static String iso(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms > 0 ? ms : System.currentTimeMillis()));
    }

    private static String sha1(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder b = new StringBuilder();
        for (byte x : d) b.append(String.format("%02x", x));
        return b.toString();
    }
}
