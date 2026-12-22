package com.example.bleremotelab;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.widget.Button;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends AppCompatActivity implements SingleShotScenario.ScenarioUiListener {
    private static final int REQ_BLE_PERMS = 101;

    private TextView tvState;
    private TextView tvReport;
    private RadioGroup rgPayload;
    private RadioGroup rgStabilization;
    private RadioGroup rgDisconnectDelay;
    private Button btnRunSingleShot;

    private BleLabTransport transport;
    private SingleShotScenario singleShotScenario;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        tvState = findViewById(R.id.tvState);
        tvReport = findViewById(R.id.tvReport);
        rgPayload = findViewById(R.id.rgPayload);
        rgStabilization = findViewById(R.id.rgStabilization);
        rgDisconnectDelay = findViewById(R.id.rgDisconnectDelay);
        btnRunSingleShot = findViewById(R.id.btnRunSingleShot);

        transport = new BleLabTransport(this);
        singleShotScenario = new SingleShotScenario(transport);
        singleShotScenario.setUiListener(this);

        btnRunSingleShot.setOnClickListener(v -> {
            if (!ensureBlePermissions()) return;
            runSingleShotTest();
        });

        ensureBlePermissions();
    }

    private void runSingleShotTest() {
        // 1. Выбранный 2-байтный пакет
        byte[] payload;
        if (rgPayload.getCheckedRadioButtonId() == R.id.rbEscHot) {
            payload = new byte[]{(byte) 0xFE, 0x0C}; // ESC HOT
        } else {
            payload = new byte[]{0x04, 0x09};        // MUTE LG
        }

        // 2. Выбранная стабилизация после CONNECTED
        long stabMs = 30L;
        int stabId = rgStabilization.getCheckedRadioButtonId();
        if (stabId == R.id.rbStab0) stabMs = 0L;
        else if (stabId == R.id.rbStab300) stabMs = 300L;

        // 3. Выбранное окно ΔT от writeCharacteristic до disconnect
        long discMs = 550L;
        int discId = rgDisconnectDelay.getCheckedRadioButtonId();
        if (discId == R.id.rbDisc250) discMs = 250L;
        else if (discId == R.id.rbDisc400) discMs = 400L;

        singleShotScenario.execute(payload, stabMs, discMs);
    }

    @Override
    public void onStateChanged(String stateText, boolean isBusy) {
        runOnUiThread(() -> {
            tvState.setText("Состояние: " + stateText);
            btnRunSingleShot.setEnabled(!isBusy);
        });
    }

    @Override
    public void onCycleFinished(String reportText) {
        runOnUiThread(() -> tvReport.setText(reportText));
    }

    private boolean ensureBlePermissions() {
        List<String> needed = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                    != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.BLUETOOTH_CONNECT);
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN)
                    != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.BLUETOOTH_SCAN);
            }
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.ACCESS_FINE_LOCATION);
            }
        }

        if (!needed.isEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toArray(new String[0]), REQ_BLE_PERMS);
            return false;
        }
        return true;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_BLE_PERMS) {
            for (int r : grantResults) {
                if (r != PackageManager.PERMISSION_GRANTED) {
                    Toast.makeText(this, "Необходимы разрешения Bluetooth для работы стенда", Toast.LENGTH_LONG).show();
                    return;
                }
            }
        }
    }

    @Override
    protected void onDestroy() {
        if (singleShotScenario != null) {
            singleShotScenario.destroy();
        }
        super.onDestroy();
    }
}
