package com.sebas.presupuesto;

import android.os.Bundle;
import androidx.activity.EdgeToEdge;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(CapturePlugin.class); // 1.2: captura de movimientos de los bancos
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
    }
}
