package com.sebas.presupuesto;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONArray;

/** Puente entre la app web y BankListener: estado, permisos y la llave del celular. */
@CapacitorPlugin(name = "BankCapture")
public class CapturePlugin extends Plugin {

    private SharedPreferences prefs() {
        return getContext().getSharedPreferences(BankListener.PREFS, Context.MODE_PRIVATE);
    }

    @PluginMethod
    public void status(PluginCall call) {
        Context ctx = getContext();
        boolean listener = NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.getPackageName());
        boolean notify = Build.VERSION.SDK_INT < 33
                || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        int queued = 0;
        try {
            queued = new JSONArray(prefs().getString("queue", "[]")).length();
        } catch (Exception ignored) {
        }
        JSObject ret = new JSObject();
        ret.put("listener", listener);
        ret.put("notify", notify);
        ret.put("configured", !prefs().getString("secret", "").isEmpty());
        ret.put("queued", queued);
        // 1.2.2: true una sola vez después de tocar el aviso "¿Qué fue esto?".
        boolean fromNotice = prefs().getBoolean("from_notice", false);
        if (fromNotice) prefs().edit().remove("from_notice").apply();
        ret.put("fromNotice", fromNotice);
        // 1.2.3: versión instalada y rastro del lector, para ver desde la app (y el servidor) si está vivo.
        try {
            ret.put("version", ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName);
        } catch (Exception ignored) {
        }
        JSObject d = new JSObject();
        for (String k : new String[]{"connected_at", "disconnected_at", "seen_at", "seen_app", "skip", "reply", "reply_at"}) {
            String v = prefs().getString("diag_" + k, null);
            if (v != null) d.put(k, v);
        }
        ret.put("diag", d);
        call.resolve(ret);
    }

    /** Guarda la llave del celular y la dirección de Supabase para que el servicio suba solo. */
    @PluginMethod
    public void setConfig(PluginCall call) {
        String secret = call.getString("secret", "");
        String url = call.getString("url", "");
        String key = call.getString("key", "");
        if (secret == null || secret.length() < 32 || url == null || url.isEmpty() || key == null || key.isEmpty()) {
            call.reject("faltan datos");
            return;
        }
        prefs().edit().putString("secret", secret).putString("url", url).putString("key", key).apply();
        BankListener.flushAsync(getContext());
        call.resolve();
    }

    /** 1.2.3: pide a Android que vuelva a conectar el lector de avisos si lo soltó. */
    @PluginMethod
    public void rebind(PluginCall call) {
        try {
            android.service.notification.NotificationListenerService.requestRebind(
                    new android.content.ComponentName(getContext(), BankListener.class));
        } catch (Throwable ignored) {
        }
        call.resolve();
    }

    @PluginMethod
    public void clearConfig(PluginCall call) {
        prefs().edit().remove("secret").apply();
        call.resolve();
    }

    @PluginMethod
    public void flush(PluginCall call) {
        BankListener.flushAsync(getContext());
        call.resolve();
    }

    /** Abre "Acceso a notificaciones" (en Android 11+ directo a MPresupuesto). */
    @PluginMethod
    public void openListenerSettings(PluginCall call) {
        Context ctx = getContext();
        try {
            Intent i;
            if (Build.VERSION.SDK_INT >= 30) {
                i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS);
                i.putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                        new android.content.ComponentName(ctx, BankListener.class).flattenToString());
            } else {
                i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Exception e) {
            Intent i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        }
        call.resolve();
    }

    /** Abre la información de la app, donde está "Permitir ajustes restringidos". */
    @PluginMethod
    public void openAppInfo(PluginCall call) {
        Context ctx = getContext();
        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.getPackageName()));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(i);
        call.resolve();
    }

    @PluginMethod
    public void requestNotify(PluginCall call) {
        if (Build.VERSION.SDK_INT >= 33 && getActivity() != null
                && ContextCompat.checkSelfPermission(getContext(), Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(getActivity(), new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7002);
        }
        call.resolve();
    }
}
