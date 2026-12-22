package com.example.bleremotelab;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.UUID;

@SuppressLint("MissingPermission")
public class BleLabTransport {
    public static final String TAG = "BLE_LAB";
    public static final String TARGET_MAC = "84:72:93:F3:D2:C4";
    public static final UUID SERVICE_UUID = UUID.fromString("0000FFF0-0000-1000-8000-00805F9B34FB");
    public static final UUID CHAR_UUID = UUID.fromString("0000FFF1-0000-1000-8000-00805F9B34FB");

    public interface TransportListener {
        void onConnected(boolean isHotSwap);
        void onReadyToWrite();
        void onDisconnected(int status);
        void onError(String message);
    }

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private BluetoothGatt activeGatt;

    // Закэшированная характеристика для настоящего HOTSWAP без discoverServices()
    private BluetoothGattCharacteristic cachedCharacteristic = null;
    private TransportListener listener;

    public BleLabTransport(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public void setListener(TransportListener listener) {
        this.listener = listener;
    }

    public void connect() {
        closeCurrentGatt();

        BluetoothManager bm = (BluetoothManager) appContext.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = (bm != null) ? bm.getAdapter() : null;
        if (adapter == null || !adapter.isEnabled()) {
            if (listener != null) listener.onError("Bluetooth выключен");
            return;
        }

        BluetoothDevice device = adapter.getRemoteDevice(TARGET_MAC);
        boolean isHotSwapReady = (cachedCharacteristic != null);
        Log.i(TAG, "connectGatt() -> " + TARGET_MAC + " (HOTSWAP_READY=" + isHotSwapReady + ")");
        activeGatt = device.connectGatt(appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
    }

    public boolean writeNoResponse(byte[] payload) {
        if (activeGatt == null) return false;

        // Берём закэшированную характеристику напрямую (работает и в HOTSWAP без discoverServices)
        BluetoothGattCharacteristic ch = cachedCharacteristic;
        if (ch == null) {
            BluetoothGattService service = activeGatt.getService(SERVICE_UUID);
            if (service != null) {
                ch = service.getCharacteristic(CHAR_UUID);
                cachedCharacteristic = ch;
            }
        }
        if (ch == null) return false;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            int res = activeGatt.writeCharacteristic(
                    ch, payload, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
            return res == android.bluetooth.BluetoothStatusCodes.SUCCESS;
        } else {
            ch.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
            ch.setValue(payload);
            return activeGatt.writeCharacteristic(ch);
        }
    }

    public void disconnect() {
        if (activeGatt != null) {
            Log.i(TAG, "Вызов gatt.disconnect()");
            activeGatt.disconnect();
        }
    }

    public void closeCurrentGatt() {
        if (activeGatt != null) {
            try {
                activeGatt.disconnect();
                activeGatt.close();
            } catch (Exception ignored) {
            }
            activeGatt = null;
        }
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
            if (status != BluetoothGatt.GATT_SUCCESS && newState != BluetoothProfile.STATE_DISCONNECTED) {
                Log.e(TAG, "GATT error status=" + status);
                closeCurrentGatt();
                if (listener != null) listener.onError("Ошибка GATT: status=" + status);
                return;
            }

            if (newState == BluetoothProfile.STATE_CONNECTED) {
                Log.i(TAG, "STATE_CONNECTED (status=" + status + ")");
                if (cachedCharacteristic != null) {
                    // Настоящий HOTSWAP: пропускаем discoverServices() и сразу переходим к записи
                    Log.i(TAG, "HOTSWAP активен: используем закэшированный handle 0xFFF1");
                    if (listener != null) {
                        listener.onConnected(true);
                        listener.onReadyToWrite();
                    }
                } else {
                    // Самый первый старт после запуска приложения: находим и кэшируем handle 0xFFF1
                    if (listener != null) listener.onConnected(false);
                    Log.i(TAG, "Первый старт: запуск discoverServices()...");
                    gatt.discoverServices();
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                Log.i(TAG, "STATE_DISCONNECTED (status=" + status + ")");
                mainHandler.postDelayed(() -> {
                    if (gatt != null) {
                        try {
                            gatt.close();
                        } catch (Exception ignored) {
                        }
                    }
                    if (activeGatt == gatt) {
                        activeGatt = null;
                    }
                }, 20);

                if (listener != null) listener.onDisconnected(status);
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt gatt, int status) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                BluetoothGattService service = gatt.getService(SERVICE_UUID);
                if (service != null) {
                    cachedCharacteristic = service.getCharacteristic(CHAR_UUID);
                }
                if (cachedCharacteristic != null) {
                    Log.i(TAG, "Характеристика 0xFFF1 закэширована для последующих HOTSWAP-выстрелов.");
                    if (listener != null) listener.onReadyToWrite();
                    return;
                }
            }
            closeCurrentGatt();
            if (listener != null) listener.onError("discoverServices failed: status=" + status);
        }
    };
}
