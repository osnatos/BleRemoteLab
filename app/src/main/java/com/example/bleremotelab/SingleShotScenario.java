package com.example.bleremotelab;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.Locale;

public class SingleShotScenario implements BleLabTransport.TransportListener {
    private static final String TAG = "SINGLE_SHOT_LAB";
    private static final long WATCHDOG_TIMEOUT_MS = 4000L;

    public interface ScenarioUiListener {
        void onStateChanged(String stateText, boolean isBusy);
        void onCycleFinished(String reportText);
    }

    private BleLabTransport transport;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private ScenarioUiListener uiListener;

    private boolean isBusy = false;
    private byte[] currentPayload;
    private long stabilizationDelayMs = 30L;
    private long disconnectDelayAfterWriteMs = 550L;

    // Временные метки одного цикла
    private long tClickMs = 0L;
    private long tConnectedMs = 0L;
    private long tWriteStartMs = 0L;
    private long tWriteEndMs = 0L;
    private long tDisconnectCalledMs = 0L;
    private long tDisconnectedMs = 0L;
    private boolean wasHotSwap = false;

    private final Runnable pendingWriteRunnable = this::performWrite;
    private final Runnable pendingDisconnectRunnable = () -> {
        tDisconnectCalledMs = SystemClock.elapsedRealtime();
        Log.i(TAG, String.format(Locale.US,
                "Таймер ΔT (%d мс от Write) сработал -> вызываем disconnect()",
                tDisconnectCalledMs - tWriteStartMs));
        updateState("Разрыв соединения...", true);
        transport.disconnect();
    };

    private final Runnable watchdogRunnable = () -> {
        if (isBusy) {
            Log.e(TAG, "WATCHDOG: Превышено время ожидания цикла (4000 мс)! Аварийный сброс.");
            cancelTimers();
            transport.closeCurrentGatt();
            isBusy = false;
            updateState("Ошибка: Таймаут Watchdog (4000 мс)", false);
        }
    };

    public SingleShotScenario(BleLabTransport transport) {
        this.transport = transport;
        this.transport.setListener(this);
    }

    public void setUiListener(ScenarioUiListener uiListener) {
        this.uiListener = uiListener;
    }

    public boolean isBusy() {
        return isBusy;
    }

    public void execute(byte[] payload, long stabilizationMs, long disconnectAfterWriteMs) {
        if (isBusy) {
            Log.w(TAG, "Отклонено: предыдущий цикл ещё выполняется.");
            return;
        }
        cancelTimers();

        this.isBusy = true;
        this.currentPayload = payload;
        this.stabilizationDelayMs = stabilizationMs;
        this.disconnectDelayAfterWriteMs = disconnectAfterWriteMs;

        this.tClickMs = SystemClock.elapsedRealtime();
        this.tConnectedMs = 0L;
        this.tWriteStartMs = 0L;
        this.tWriteEndMs = 0L;
        this.tDisconnectCalledMs = 0L;
        this.tDisconnectedMs = 0L;

        Log.i(TAG, String.format(Locale.US,
                "=== СТАРТ ЦИКЛА: payload=[%02X %02X], stab=%d мс, ΔT_disc=%d мс ===",
                payload[0], payload[1], stabilizationMs, disconnectAfterWriteMs));

        updateState("Подключение к плате...", true);
        handler.postDelayed(watchdogRunnable, WATCHDOG_TIMEOUT_MS);
        transport.connect();
    }

    @Override
    public void onConnected(boolean isHotSwap) {
        this.wasHotSwap = isHotSwap;
        this.tConnectedMs = SystemClock.elapsedRealtime();
        Log.i(TAG, String.format(Locale.US,
                "CONNECTED за %d мс (HOTSWAP=%b)", (tConnectedMs - tClickMs), isHotSwap));
        updateState("Соединено, подготовка записи...", true);
    }

    @Override
    public void onReadyToWrite() {
        if (stabilizationDelayMs > 0) {
            handler.removeCallbacks(pendingWriteRunnable);
            handler.postDelayed(pendingWriteRunnable, stabilizationDelayMs);
        } else {
            performWrite();
        }
    }

    private void performWrite() {
        tWriteStartMs = SystemClock.elapsedRealtime();
        boolean ok = transport.writeNoResponse(currentPayload);
        tWriteEndMs = SystemClock.elapsedRealtime();

        if (ok) {
            Log.i(TAG, String.format(Locale.US,
                    "WRITE_NO_RESPONSE OK (вызов API: %d мс). Запуск таймера ΔT=%d мс...",
                    (tWriteEndMs - tWriteStartMs), disconnectDelayAfterWriteMs));
            updateState("Пакет отправлен, ждём ΔT=" + disconnectDelayAfterWriteMs + " мс...", true);

            // Опорная точка T0 = tWriteStartMs
            handler.removeCallbacks(pendingDisconnectRunnable);
            handler.postDelayed(pendingDisconnectRunnable, disconnectDelayAfterWriteMs);
        } else {
            Log.e(TAG, "writeNoResponse вернул false!");
            cancelTimers();
            transport.closeCurrentGatt();
            isBusy = false;
            updateState("Ошибка записи writeCharacteristic()", false);
        }
    }

    @Override
    public void onDisconnected(int status) {
        tDisconnectedMs = SystemClock.elapsedRealtime();
        cancelTimers();
        isBusy = false;

        long connectDur = (tConnectedMs > 0) ? (tConnectedMs - tClickMs) : -1;
        long connToWriteDur = (tWriteStartMs > 0 && tConnectedMs > 0) ? (tWriteStartMs - tConnectedMs) : -1;
        long writeApiDur = (tWriteEndMs >= tWriteStartMs) ? (tWriteEndMs - tWriteStartMs) : -1;
        long writeToDiscCallDur = (tDisconnectCalledMs > 0 && tWriteStartMs > 0) ? (tDisconnectCalledMs - tWriteStartMs) : -1;
        long totalDur = tDisconnectedMs - tClickMs;

        String report = String.format(Locale.US,
                "Режим: %s (disconnect status=%d)\n" +
                        "1. Click -> CONNECTED:      %d мс\n" +
                        "2. CONNECTED -> Write (T0): %d мс\n" +
                        "3. Вызов API Write:         %d мс\n" +
                        "4. T0 -> вызов Disconnect:  %d мс (цель: %d мс)\n" +
                        "5. Полный цикл (Click->Off):%d мс",
                wasHotSwap ? "HOTSWAP (без discover)" : "ПЕРВЫЙ СТАРТ (с discover)",
                status,
                connectDur,
                connToWriteDur,
                writeApiDur,
                writeToDiscCallDur,
                disconnectDelayAfterWriteMs,
                totalDur
        );

        Log.i(TAG, "\n" + report);
        updateState("Готово (цикл завершён за " + totalDur + " мс)", false);
        if (uiListener != null) uiListener.onCycleFinished(report);
    }

    @Override
    public void onError(String message) {
        cancelTimers();
        isBusy = false;
        updateState(message, false);
    }

    private void cancelTimers() {
        handler.removeCallbacks(pendingWriteRunnable);
        handler.removeCallbacks(pendingDisconnectRunnable);
        handler.removeCallbacks(watchdogRunnable);
    }

    private void updateState(String text, boolean busy) {
        if (uiListener != null) {
            uiListener.onStateChanged(text, busy);
        }
    }

    public void destroy() {
        cancelTimers();
        transport.closeCurrentGatt();
    }
}
