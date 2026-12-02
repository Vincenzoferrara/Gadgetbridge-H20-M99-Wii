/*  Copyright (C) 2026 Gadgetbridge contributors

    This file is part of Gadgetbridge.

    Gadgetbridge is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    Gadgetbridge is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU Affero General Public License for more details.

    You should have received a copy of the GNU Affero General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>. */
package nodomain.freeyourgadget.gadgetbridge.service.devices.nintendowii;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.widget.Toast;

import androidx.core.content.ContextCompat;

import org.lsposed.hiddenapibypass.HiddenApiBypass;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import nodomain.freeyourgadget.gadgetbridge.GBApplication;
import nodomain.freeyourgadget.gadgetbridge.database.DBHandler;
import nodomain.freeyourgadget.gadgetbridge.devices.GenericWeightSampleProvider;
import nodomain.freeyourgadget.gadgetbridge.entities.GenericWeightSample;
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice;
import nodomain.freeyourgadget.gadgetbridge.service.AbstractDeviceSupport;
import nodomain.freeyourgadget.gadgetbridge.util.GB;

/**
 * Nintendo Wii Balance Board (RVL-WBC-01) support.
 * <p>
 * Protocol: <a href="https://wiibrew.org/wiki/Wii_Balance_Board">wiibrew</a>.
 * <p>
 * The board is a Bluetooth Classic HID device and the platform HID host owns its L2CAP PSMs, so
 * the reports are reached through the system HID host profile (the API is hidden, hence
 * {@link HiddenApiBypass}) and the {@code android.bluetooth.input.profile.action.REPORT}
 * broadcast. Input reports arrive as {@code [reportId, ...]}, the HID 0xA1 header is stripped by
 * the stack; output reports are sent as hex strings that include the report id.
 */
public class WiiBalanceBoardDeviceSupport extends AbstractDeviceSupport {
    private static final Logger LOG = LoggerFactory.getLogger(WiiBalanceBoardDeviceSupport.class);

    /** BluetoothProfile.HID_HOST, hidden from the public SDK (value stable since API 11). */
    private static final int PROFILE_HID_HOST = 4;

    private static final byte REPORT_TYPE_INPUT = 0x01;
    private static final byte REPORT_TYPE_OUTPUT = 0x02;

    private static final byte REPORT_MEMORY = 0x21;
    private static final byte REPORT_SENSORS = 0x32;

    private static final String ACTION_REPORT = "android.bluetooth.input.profile.action.REPORT";
    private static final String EXTRA_REPORT = "android.bluetooth.BluetoothHidHost.extra.REPORT";

    /** Calibration is the 24 bytes at 0xA40024 (TR BR TL BL at 0, 17 and 34 kg). */
    private static final int CALIB_BASE = 0x24;
    private static final int CALIB_LEN = 24;

    private static final long SAMPLE_INTERVAL_MS = 3000;
    private static final float MIN_TOTAL_KG = 3.0f;

    private final AtomicBoolean connecting = new AtomicBoolean(false);
    private volatile boolean disposed = false;

    private volatile BluetoothAdapter adapter;
    private volatile BluetoothDevice btDevice;
    private volatile BluetoothProfile hidHostProxy;
    private volatile boolean hidConnected = false;
    private volatile Method setReportMethod;
    private volatile Method getReportMethod;
    private volatile Method connectMethod;
    private volatile Method disconnectMethod;

    private volatile BroadcastReceiver reportReceiver;
    private volatile Thread pollThread;
    private volatile byte pollReportId = REPORT_SENSORS;
    private volatile ExecutorService persistExecutor;

    private final Object reportLock = new Object();
    private final byte[] calibrationBytes = new byte[CALIB_LEN];
    private final boolean[] calibrationGot = new boolean[CALIB_LEN];

    private int[] cal0 = new int[4]; // TR, BR, TL, BL
    private int[] cal17 = new int[4];
    private int[] cal34 = new int[4];
    private volatile boolean calibrationOk = false;

    private volatile long lastSampleTime = 0;

    @Override
    public boolean connect() {
        if (disposed || connecting.getAndSet(true)) {
            LOG.warn("Wii Balance Board is already connecting");
            return true;
        }
        getDevice().setUpdateState(GBDevice.State.CONNECTING, getContext());
        final Thread thread = new Thread(this::connectAndRun, "GB-WBB-" + getDevice().getAddress());
        thread.setDaemon(true);
        thread.start();
        return true;
    }

    @Override
    public boolean useAutoConnect() {
        return false;
    }

    public void disconnect() {
        hidConnected = false;
        cleanup();
        final GBDevice device = getDevice();
        if (device != null && device.isConnected()) {
            device.setUpdateState(GBDevice.State.NOT_CONNECTED, getContext());
        }
    }

    @Override
    public void dispose() {
        disposed = true;
        hidConnected = false;
        cleanup();
    }

    private void connectAndRun() {
        try {
            // BluetoothHidHost#connect/setReport/getReport are hidden APIs.
            try {
                HiddenApiBypass.addHiddenApiExemptions("");
            } catch (final Throwable t) {
                LOG.warn("Could not install hidden API exemptions", t);
            }

            adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) {
                throw new IOException("Bluetooth is not available");
            }
            btDevice = adapter.getRemoteDevice(getDevice().getAddress());
            LOG.info("HID host connect to {} (bonded={})",
                    btDevice.getAddress(), btDevice.getBondState() == BluetoothDevice.BOND_BONDED);

            if (adapter.isDiscovering()) {
                adapter.cancelDiscovery();
                Thread.sleep(300);
            }

            obtainHidHostProxy();
            ensureHidConnected();
            registerReportReceiver();
            getDevice().setUpdateState(GBDevice.State.CONNECTED, getContext());

            startPolling(REPORT_MEMORY);
            Thread.sleep(200);
            sendOutputReport(new byte[]{0x11, 0x10}); // player LED 1 on, also wakes the board
            Thread.sleep(100);

            readCalibration();

            pollReportId = REPORT_SENSORS;
            Thread.sleep(100);
            sendOutputReport(new byte[]{0x12, 0x00, REPORT_SENSORS}); // continuous 0x32 reports

            getDevice().setUpdateState(GBDevice.State.INITIALIZED, getContext());
            LOG.info("Wii Balance Board initialized");

            keepAlive();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            LOG.warn("Wii Balance Board connection interrupted");
        } catch (final Exception e) {
            LOG.error("Wii Balance Board connection failed", e);
            if (!disposed) {
                GB.toast(getContext(), "Wii Balance Board: " + e.getMessage(), Toast.LENGTH_LONG, GB.ERROR);
            }
        } finally {
            connecting.set(false);
            hidConnected = false;
            cleanup();
            final GBDevice device = getDevice();
            if (device != null && device.isConnected()) {
                device.setUpdateState(GBDevice.State.NOT_CONNECTED, getContext());
            }
        }
    }

    /** Keeps the connection thread alive until the board, the profile or the user drops it. */
    private void keepAlive() throws InterruptedException {
        while (!disposed && hidConnected) {
            Thread.sleep(1000);
            final BluetoothProfile proxy = hidHostProxy;
            final BluetoothDevice device = btDevice;
            if (proxy == null || device == null) {
                break;
            }
            int state;
            try {
                state = proxy.getConnectionState(device);
            } catch (final Exception e) {
                LOG.debug("Could not read HID host state: {}", e.getMessage());
                break;
            }
            if (state != BluetoothProfile.STATE_CONNECTED) {
                LOG.info("HID host disconnected from the board (state={})", state);
                break;
            }
        }
    }

    private void obtainHidHostProxy() throws IOException {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<BluetoothProfile> proxyRef = new AtomicReference<>();
        final BluetoothProfile.ServiceListener listener = new BluetoothProfile.ServiceListener() {
            @Override
            public void onServiceConnected(final int profile, final BluetoothProfile proxy) {
                proxyRef.set(proxy);
                latch.countDown();
            }

            @Override
            public void onServiceDisconnected(final int profile) {
                hidConnected = false;
            }
        };

        if (!adapter.getProfileProxy(getContext(), listener, PROFILE_HID_HOST)) {
            throw new IOException("HID host profile is not available");
        }
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IOException("Timed out waiting for the HID host profile");
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting for the HID host profile");
        }

        final BluetoothProfile proxy = proxyRef.get();
        if (proxy == null) {
            throw new IOException("HID host profile proxy is null");
        }
        hidHostProxy = proxy;

        try {
            setReportMethod = resolveMethod(proxy.getClass(), "setReport",
                    BluetoothDevice.class, byte.class, String.class);
            getReportMethod = resolveMethod(proxy.getClass(), "getReport",
                    BluetoothDevice.class, byte.class, byte.class, int.class);
            connectMethod = resolveMethod(proxy.getClass(), "connect", BluetoothDevice.class);
            disconnectMethod = resolveMethod(proxy.getClass(), "disconnect", BluetoothDevice.class);
        } catch (final NoSuchMethodException e) {
            throw new IOException("HID host API is not available", e);
        }
        LOG.info("HID host profile proxy ready ({})", proxy.getClass().getName());
    }

    private static Method resolveMethod(final Class<?> clazz, final String name, final Class<?>... params)
            throws NoSuchMethodException {
        try {
            return HiddenApiBypass.getDeclaredMethod(clazz, name, params);
        } catch (final Throwable t) {
            final Method method = clazz.getDeclaredMethod(name, params);
            method.setAccessible(true);
            return method;
        }
    }

    private void ensureHidConnected() throws IOException, InterruptedException {
        final BluetoothProfile proxy = hidHostProxy;
        final BluetoothDevice device = btDevice;
        if (proxy == null || device == null) {
            throw new IOException("HID host profile is not ready");
        }

        int state = proxy.getConnectionState(device);
        LOG.info("HID host state for the board: {}", state);
        if (state == BluetoothProfile.STATE_CONNECTED) {
            hidConnected = true;
            return;
        }
        if (state == BluetoothProfile.STATE_DISCONNECTING) {
            Thread.sleep(1000);
        }

        final long deadline = System.currentTimeMillis() + 30_000;
        long nextConnectAttempt = 0;
        while (!disposed && !Thread.currentThread().isInterrupted()) {
            state = proxy.getConnectionState(device);
            if (state == BluetoothProfile.STATE_CONNECTED) {
                hidConnected = true;
                LOG.info("HID host connected to the board");
                return;
            }

            final long now = System.currentTimeMillis();
            if (connectMethod != null && now >= nextConnectAttempt) {
                try {
                    LOG.info("HID host connect() -> {}", connectMethod.invoke(proxy, device));
                } catch (final Exception e) {
                    LOG.warn("HID host connect() failed", e);
                }
                nextConnectAttempt = now + 5000;
            }

            if (now > deadline) {
                throw new IOException("the board did not connect (HID host state " + state + ")");
            }
            Thread.sleep(250);
        }
        throw new IOException("connection cancelled");
    }

    private void registerReportReceiver() {
        if (reportReceiver != null) {
            return;
        }
        final BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(final Context context, final Intent intent) {
                if (!ACTION_REPORT.equals(intent.getAction())) {
                    return;
                }
                final BluetoothDevice device = getReportDevice(intent);
                final GBDevice gbDevice = getDevice();
                if (device == null || gbDevice == null || !device.getAddress().equals(gbDevice.getAddress())) {
                    return;
                }
                final byte[] report = intent.getByteArrayExtra(EXTRA_REPORT);
                if (report != null && report.length > 0) {
                    handleReport(report);
                }
            }
        };
        // The report is broadcast by the Bluetooth stack, in another process.
        ContextCompat.registerReceiver(getContext(), receiver,
                new IntentFilter(ACTION_REPORT), ContextCompat.RECEIVER_EXPORTED);
        reportReceiver = receiver;
    }

    private static BluetoothDevice getReportDevice(final Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
        }
        return intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
    }

    private void startPolling(final byte reportId) {
        pollReportId = reportId;
        if (pollThread != null && pollThread.isAlive()) {
            return;
        }
        final Thread thread = new Thread(() -> {
            while (!disposed && hidConnected) {
                requestReport(pollReportId);
                try {
                    Thread.sleep(16);
                } catch (final InterruptedException e) {
                    break;
                }
            }
        }, "GB-WBB-poll");
        thread.setDaemon(true);
        pollThread = thread;
        thread.start();
    }

    private void stopPolling() {
        final Thread thread = pollThread;
        pollThread = null;
        if (thread != null) {
            thread.interrupt();
        }
    }

    private void requestReport(final byte reportId) {
        final Method method = getReportMethod;
        final BluetoothProfile proxy = hidHostProxy;
        final BluetoothDevice device = btDevice;
        if (method == null || proxy == null || device == null || !hidConnected) {
            return;
        }
        try {
            method.invoke(proxy, device, REPORT_TYPE_INPUT, reportId, 32);
        } catch (final Exception e) {
            LOG.debug("getReport(0x{}) failed: {}", Integer.toHexString(reportId), e.getMessage());
        }
    }

    private void sendOutputReport(final byte[] report) {
        final Method method = setReportMethod;
        final BluetoothProfile proxy = hidHostProxy;
        final BluetoothDevice device = btDevice;
        if (method == null || proxy == null || device == null) {
            LOG.warn("Cannot send {}: HID host is not ready", toHex(report));
            return;
        }
        try {
            LOG.debug("Output report {} -> {}", toHex(report), method.invoke(proxy, device, REPORT_TYPE_OUTPUT, toHex(report)));
        } catch (final Exception e) {
            LOG.warn("setReport({}) failed", toHex(report), e);
        }
    }

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private static String toHex(final byte[] data) {
        final char[] out = new char[data.length * 2];
        for (int i = 0; i < data.length; i++) {
            out[i * 2] = HEX[(data[i] >> 4) & 0x0F];
            out[i * 2 + 1] = HEX[data[i] & 0x0F];
        }
        return new String(out);
    }

    private void readCalibration() throws InterruptedException {
        synchronized (reportLock) {
            Arrays.fill(calibrationGot, false);
        }
        calibrationOk = false;

        // Read memory: 17 | address space (0x04 = registers) | address (3 bytes BE) | size (2 bytes BE)
        sendOutputReport(new byte[]{0x17, 0x04, (byte) 0xA4, 0x00, 0x20, 0x00, 0x10});
        Thread.sleep(200);
        sendOutputReport(new byte[]{0x17, 0x04, (byte) 0xA4, 0x00, 0x30, 0x00, 0x10});

        final long deadline = System.currentTimeMillis() + 3000;
        int got = 0;
        while (!disposed && System.currentTimeMillis() < deadline) {
            synchronized (reportLock) {
                got = 0;
                for (final boolean b : calibrationGot) {
                    if (b) {
                        got++;
                    }
                }
            }
            if (got >= CALIB_LEN) {
                break;
            }
            Thread.sleep(50);
        }

        if (got < CALIB_LEN) {
            LOG.warn("Incomplete calibration, dropping the board ({}/{} bytes)", got, CALIB_LEN);
            return;
        }

        final byte[] data;
        synchronized (reportLock) {
            data = calibrationBytes.clone();
        }

        final ByteBuffer buffer = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
        final int[] values = new int[12];
        for (int i = 0; i < values.length; i++) {
            values[i] = buffer.getShort() & 0xFFFF;
        }
        // Layout: TR0 BR0 TL0 BL0, TR17 BR17 TL17 BL17, TR34 BR34 TL34 BL34
        cal0 = new int[]{values[0], values[1], values[2], values[3]};
        cal17 = new int[]{values[4], values[5], values[6], values[7]};
        cal34 = new int[]{values[8], values[9], values[10], values[11]};
        calibrationOk = true;
        LOG.info("Calibration: TR {}/{}/{}, BR {}/{}/{}, TL {}/{}/{}, BL {}/{}/{}",
                cal0[0], cal17[0], cal34[0], cal0[1], cal17[1], cal34[1],
                cal0[2], cal17[2], cal34[2], cal0[3], cal17[3], cal34[3]);
    }

    private void handleReport(final byte[] data) {
        switch (data[0] & 0xFF) {
            case 0x21:
                handleMemoryReport(data);
                break;
            case 0x32:
            case 0x34:
                handleSensorReport(data);
                break;
            default:
                LOG.trace("Ignoring HID input report 0x{}", Integer.toHexString(data[0] & 0xFF));
                break;
        }
    }

    /** Input report 0x21: 21 BB BB SE AH AL, then 16 data bytes. */
    private void handleMemoryReport(final byte[] data) {
        if (data.length < 7) {
            return;
        }
        final int error = data[3] & 0x0F;
        if (error != 0) {
            LOG.warn("Memory read failed with error {}", error);
            return;
        }
        final int address = ((data[4] & 0xFF) << 8) | (data[5] & 0xFF);
        synchronized (reportLock) {
            for (int i = 6; i < data.length; i++) {
                final int offset = address + (i - 6) - CALIB_BASE;
                if (offset >= 0 && offset < CALIB_LEN) {
                    calibrationBytes[offset] = data[i];
                    calibrationGot[offset] = true;
                }
            }
        }
    }

    /** Input report 0x32/0x34: 32 BB BB TR BR TL BL (one uint16 big endian each). */
    private void handleSensorReport(final byte[] data) {
        if (!calibrationOk || data.length < 11) {
            return;
        }

        float total = 0f;
        for (int i = 0; i < 4; i++) {
            final int raw = ((data[3 + i * 2] & 0xFF) << 8) | (data[4 + i * 2] & 0xFF);
            total += interpolate(raw, cal0[i], cal17[i], cal34[i]);
        }

        if (total < MIN_TOTAL_KG) {
            lastSampleTime = 0;
            return;
        }

        final long now = System.currentTimeMillis();
        if (now - lastSampleTime < SAMPLE_INTERVAL_MS) {
            return;
        }
        lastSampleTime = now;
        LOG.debug("Weight {} kg", total);
        persistWeight(total);
    }

    /** The calibration points are at 0, 17 and 34 kg; interpolate between them. */
    private static float interpolate(final int raw, final int at0, final int at17, final int at34) {
        if (raw < at0) {
            return 0f;
        }
        if (raw < at17) {
            return at17 == at0 ? 0f : 17f * (raw - at0) / (float) (at17 - at0);
        }
        if (raw < at34) {
            return at34 == at17 ? 17f : 17f * (raw - at17) / (float) (at34 - at17) + 17f;
        }
        return 34f;
    }

    private void persistWeight(final float totalKg) {
        final ExecutorService executor;
        synchronized (reportLock) {
            if (persistExecutor == null) {
                persistExecutor = Executors.newSingleThreadExecutor();
            }
            executor = persistExecutor;
        }
        try {
            executor.execute(() -> {
                try (DBHandler db = GBApplication.acquireDB()) {
                    final GenericWeightSampleProvider provider = new GenericWeightSampleProvider(getDevice(), db.getDaoSession());
                    final GenericWeightSample sample = new GenericWeightSample();
                    sample.setTimestamp(System.currentTimeMillis());
                    sample.setWeightKg(totalKg);
                    if (provider.persistSamples(sample, getContext())) {
                        // let the dashboard and charts know there is a new value to show
                        GB.signalActivityDataFinish(getDevice());
                    }
                } catch (final Exception e) {
                    LOG.error("Failed to store the weight sample", e);
                }
            });
        } catch (final Exception e) {
            LOG.debug("Could not queue the weight sample: {}", e.getMessage());
        }
    }

    private void cleanup() {
        stopPolling();
        unregisterReportReceiver();
        shutdownPersistExecutor();
        closeHidHost();
    }

    private void shutdownPersistExecutor() {
        final ExecutorService executor;
        synchronized (reportLock) {
            executor = persistExecutor;
            persistExecutor = null;
        }
        if (executor != null) {
            executor.shutdown();
        }
    }

    private void unregisterReportReceiver() {
        final BroadcastReceiver receiver = reportReceiver;
        reportReceiver = null;
        if (receiver != null) {
            try {
                getContext().unregisterReceiver(receiver);
            } catch (final Exception ignored) {
            }
        }
    }

    private void closeHidHost() {
        final BluetoothProfile proxy = hidHostProxy;
        final BluetoothDevice device = btDevice;
        final Method disconnect = disconnectMethod;
        hidHostProxy = null;
        setReportMethod = null;
        getReportMethod = null;
        connectMethod = null;
        disconnectMethod = null;

        if (proxy == null) {
            return;
        }
        if (device != null && disconnect != null) {
            try {
                disconnect.invoke(proxy, device);
            } catch (final Exception e) {
                LOG.debug("HID host disconnect failed: {}", e.getMessage());
            }
        }
        try {
            adapter.closeProfileProxy(PROFILE_HID_HOST, proxy);
        } catch (final Exception e) {
            LOG.debug("closeProfileProxy failed: {}", e.getMessage());
        }
    }
}
