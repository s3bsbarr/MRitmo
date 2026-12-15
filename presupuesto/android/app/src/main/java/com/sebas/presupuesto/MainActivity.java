package com.sebas.presupuesto;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import androidx.activity.EdgeToEdge;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(CapturePlugin.class); // 1.2: captura de movimientos de los bancos
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        markNotice(getIntent());
    }

    // 1.2.2: si la app ya estaba abierta, el toque en "¿Qué fue esto?" llega aquí.
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (markNotice(intent) && getBridge() != null) {
            getBridge().triggerWindowJSEvent("mpcaptura");
        }
    }

    /** Deja anotado que se abrió desde el aviso; la página lo lee con BankCapture.status(). */
    private boolean markNotice(Intent intent) {
        if (intent == null || !"captura".equals(intent.getStringExtra("from"))) return false;
        intent.removeExtra("from");
        getSharedPreferences(BankListener.PREFS, Context.MODE_PRIVATE).edit().putBoolean("from_notice", true).apply();
        return true;
    }
}
