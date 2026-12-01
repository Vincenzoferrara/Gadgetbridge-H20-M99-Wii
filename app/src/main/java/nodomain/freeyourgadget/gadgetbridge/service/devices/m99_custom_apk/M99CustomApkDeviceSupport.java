/*  Copyright (C) 2026 Freeyourgadget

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
package nodomain.freeyourgadget.gadgetbridge.service.devices.m99_custom_apk;

import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCharacteristic;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;

import org.json.JSONException;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.UUID;

import nodomain.freeyourgadget.gadgetbridge.GBApplication;
import nodomain.freeyourgadget.gadgetbridge.database.DBHandler;
import nodomain.freeyourgadget.gadgetbridge.database.DBHelper;
import nodomain.freeyourgadget.gadgetbridge.deviceevents.GBDeviceEventBatteryInfo;
import nodomain.freeyourgadget.gadgetbridge.devices.GenericHeartRateSampleProvider;
import nodomain.freeyourgadget.gadgetbridge.devices.GenericSleepStageSampleProvider;
import nodomain.freeyourgadget.gadgetbridge.devices.GenericSpo2SampleProvider;
import nodomain.freeyourgadget.gadgetbridge.devices.m99_custom_apk.M99CustomApkConstants;
import nodomain.freeyourgadget.gadgetbridge.devices.m99_custom_apk.M99CustomApkProtocol;
import nodomain.freeyourgadget.gadgetbridge.devices.GloryFitStepsSampleProvider;
import nodomain.freeyourgadget.gadgetbridge.entities.DaoSession;
import nodomain.freeyourgadget.gadgetbridge.entities.Device;
import nodomain.freeyourgadget.gadgetbridge.entities.GloryFitStepsSample;
import nodomain.freeyourgadget.gadgetbridge.entities.GloryFitStepsSampleDao;
import nodomain.freeyourgadget.gadgetbridge.entities.User;
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice;
import nodomain.freeyourgadget.gadgetbridge.model.NotificationSpec;
import nodomain.freeyourgadget.gadgetbridge.entities.GenericHeartRateSample;
import nodomain.freeyourgadget.gadgetbridge.entities.GenericSleepStageSample;
import nodomain.freeyourgadget.gadgetbridge.entities.GenericSpo2Sample;
import nodomain.freeyourgadget.gadgetbridge.model.ActivityKind;
import nodomain.freeyourgadget.gadgetbridge.service.btle.AbstractBTLESingleDeviceSupport;
import nodomain.freeyourgadget.gadgetbridge.service.btle.TransactionBuilder;
import nodomain.freeyourgadget.gadgetbridge.util.BitmapUtil;

/**
 * BLE/NUS support for M99_CUSTOM_APK (Gadgetbridge Watch Protocol v0).
 *
 * <p>Supports: hello/caps, sample HR/SpO2/steps/battery, notification push to watch.</p>
 */
public class M99CustomApkDeviceSupport extends AbstractBTLESingleDeviceSupport {

    private static final Logger LOG = LoggerFactory.getLogger(M99CustomApkDeviceSupport.class);
    private static final int MAX_ICON_PX = 48;
    private static final int MAX_PICTURE_PX = 128;
    private static final int MAX_ICON_BYTES = 8 * 1024;
    private static final int MAX_PICTURE_BYTES = 24 * 1024;

    private BluetoothGattCharacteristic rxWriteCharacteristic; // phone -> watch (NUS RX)
    private BluetoothGattCharacteristic txNotifyCharacteristic; // watch -> phone (NUS TX)
    private final M99CustomApkProtocol protocol = new M99CustomApkProtocol();
    private JSONObject lastCaps;

    public M99CustomApkDeviceSupport() {
        super(LOG);
        addSupportedService(M99CustomApkConstants.UUID_SERVICE_NUS);
    }

    @Override
    protected TransactionBuilder initializeDevice(final TransactionBuilder builder) {
        LOG.info("Initializing M99_CUSTOM_APK (protocol v{})", M99CustomApkConstants.PROTOCOL_VERSION);
        // This device is a notification mirror; the stock GB setting defaults to
        // "only when screen is off". Enable it so notifications are also forwarded
        // while the phone screen is on.
        enableNotificationsWhenScreenOn();
        builder.setDeviceState(GBDevice.State.INITIALIZING);

        rxWriteCharacteristic = getCharacteristic(M99CustomApkConstants.UUID_CHARACTERISTIC_NUS_RX);
        txNotifyCharacteristic = getCharacteristic(M99CustomApkConstants.UUID_CHARACTERISTIC_NUS_TX);
        if (rxWriteCharacteristic == null || txNotifyCharacteristic == null) {
            LOG.warn("M99 NUS characteristics missing (rxWrite={}, txNotify={}), waiting for reconnect",
                    rxWriteCharacteristic != null, txNotifyCharacteristic != null);
            builder.setDeviceState(GBDevice.State.WAITING_FOR_RECONNECT);
            return builder;
        }

        builder.setCallback(this);
        builder.requestMtu(247);
        builder.notify(txNotifyCharacteristic, true);
        sendJson(builder, safeBuildCmd(M99CustomApkConstants.CMD_GET_CAPS), "get_caps");

        builder.setDeviceState(GBDevice.State.INITIALIZED);
        LOG.info("M99_CUSTOM_APK initialization transaction queued");
        return builder;
    }

    private void enableNotificationsWhenScreenOn() {
        try {
            PreferenceManager.getDefaultSharedPreferences(getContext())
                    .edit()
                    .putBoolean("notifications_generic_whenscreenon", true)
                    .apply();
        } catch (final Exception e) {
            LOG.warn("Could not enable screen-on notification forwarding", e);
        }
    }

    @Override
    public boolean onCharacteristicChanged(final BluetoothGatt gatt,
                                           final BluetoothGattCharacteristic characteristic,
                                           final byte[] value) {
        if (super.onCharacteristicChanged(gatt, characteristic, value)) {
            return true;
        }
        final UUID uuid = characteristic.getUuid();
        if (!M99CustomApkConstants.UUID_CHARACTERISTIC_NUS_TX.equals(uuid)) {
            return false;
        }
        if (value == null || value.length == 0) {
            return true;
        }
        final String chunk = new String(value, StandardCharsets.UTF_8);
        LOG.debug("M99 NUS RX chunk: {}", chunk);
        final List<M99CustomApkProtocol.ParsedMessage> messages = protocol.consume(chunk);
        for (final M99CustomApkProtocol.ParsedMessage msg : messages) {
            handleMessage(msg);
        }
        return true;
    }

    private void handleMessage(@NonNull final M99CustomApkProtocol.ParsedMessage msg) {
        LOG.debug("M99 msg type={} msg_id={} src={}", msg.type, msg.msgId, msg.src);
        switch (msg.type) {
            case M99CustomApkConstants.TYPE_HELLO:
            case M99CustomApkConstants.TYPE_CAPS:
                handleCaps(msg);
                break;
            case M99CustomApkConstants.TYPE_SAMPLE:
                handleSample(msg.payload);
                break;
            case M99CustomApkConstants.TYPE_SAMPLE_BATCH:
                handleSampleBatch(msg.payload);
                break;
            case M99CustomApkConstants.TYPE_SYNC_ACK:
                LOG.info("M99 sync_ack received: {}", msg.payload);
                break;
            case M99CustomApkConstants.TYPE_CMD_ACK:
                LOG.info("M99 cmd_ack for={} ok={}", msg.payload.optString(M99CustomApkConstants.PAYLOAD_FOR),
                        msg.payload.opt(M99CustomApkConstants.PAYLOAD_OK));
                break;
            case M99CustomApkConstants.TYPE_ERROR:
                LOG.warn("M99 error for={} code={} message={}",
                        msg.payload.optString(M99CustomApkConstants.PAYLOAD_FOR),
                        msg.payload.optString(M99CustomApkConstants.PAYLOAD_CODE),
                        msg.payload.optString(M99CustomApkConstants.PAYLOAD_MESSAGE));
                break;
            case M99CustomApkConstants.TYPE_PING:
                sendCmd(M99CustomApkConstants.CMD_PING);
                break;
            case M99CustomApkConstants.TYPE_PONG:
                LOG.debug("M99 pong received");
                break;
            case M99CustomApkConstants.TYPE_CHUNK:
                LOG.warn("M99 chunk not implemented msg_id={} seq={}", msg.msgId, msg.payload.opt("seq"));
                break;
            default:
                LOG.info("M99 unknown message type '{}': {}", msg.type, msg.envelope);
                break;
        }
    }

    private void handleCaps(@NonNull final M99CustomApkProtocol.ParsedMessage msg) {
        lastCaps = msg.payload;
        LOG.info("M99 caps/hello: device={} model={} fw={} caps={}",
                msg.payload.optString("device"),
                msg.payload.optString("model"),
                msg.payload.optString("fw"),
                msg.payload.opt(M99CustomApkConstants.PAYLOAD_CAPABILITIES));
    }

    private void handleSample(@NonNull final JSONObject payload) {
        final M99CustomApkProtocol.Sample sample = M99CustomApkProtocol.parseSample(payload);
        dispatchSample(sample);
    }

    private void handleSampleBatch(@NonNull final JSONObject payload) {
        final List<M99CustomApkProtocol.Sample> samples = M99CustomApkProtocol.parseSampleBatch(payload);
        LOG.info("M99 sample_batch count={} from_id={} to_id={} has_more={}",
                samples.size(), payload.opt("from_id"), payload.opt("to_id"), payload.opt("has_more"));
        for (final M99CustomApkProtocol.Sample sample : samples) {
            dispatchSample(sample);
        }
        // Ack batch if it carries to_id so watch can clear outbox
        if (payload.has("to_id")) {
            sendSyncAck(payload.optLong("to_id"), true);
        }
    }

    private void dispatchSample(@NonNull final M99CustomApkProtocol.Sample sample) {
        if (sample.sensor == null) return;
        switch (sample.sensor) {
            case "battery":
                handleBatterySample(sample);
                break;
            case "heart_rate":
                handleHeartRateSample(sample);
                break;
            case "spo2":
                handleSpo2Sample(sample);
                break;
            case "steps":
                handleStepsSample(sample);
                break;
            case "activity":
                handleActivitySample(sample);
                break;
            case "sleep_stage":
                handleSleepStageSample(sample);
                break;
            case "sleep":
                // Session summary - stage samples carry the chart data; log for debug.
                LOG.info("M99 sleep session summary: start={} durationMs={} value={}",
                        sample.ts, sample.durationMs, sample.valueNum != null ? sample.valueNum : sample.valueText);
                break;
            default:
                LOG.debug("M99 sample not mapped: sensor={} value={} unit={}", sample.sensor,
                        sample.valueNum != null ? sample.valueNum : sample.valueText, sample.unit);
                break;
        }
    }

    private void handleBatterySample(@NonNull final M99CustomApkProtocol.Sample sample) {
        if (sample.valueNum == null) return;
        final int level = (int) Math.round(sample.valueNum);
        if (level < 0 || level > 100) return;
        final GBDeviceEventBatteryInfo event = new GBDeviceEventBatteryInfo();
        event.level = (short) level;
        evaluateGBDeviceEvent(event);
    }

    private void handleHeartRateSample(@NonNull final M99CustomApkProtocol.Sample sample) {
        if (sample.valueNum == null) return;
        final int bpm = (int) Math.round(sample.valueNum);
        if (bpm <= 0) return;
        final long ts = sample.ts != null ? sample.ts : System.currentTimeMillis();
        try (DBHandler handler = GBApplication.acquireDB()) {
            final DaoSession session = handler.getDaoSession();
            final Device device = DBHelper.findDevice(getDevice(), session);
            final User user = DBHelper.getUser(session);
            if (device == null || user == null) return;
            new GenericHeartRateSampleProvider(getDevice(), session).addSample(
                    new GenericHeartRateSample(ts, device.getId(), user.getId(), bpm));
            LOG.info("M99 HR stored: {} bpm @{}", bpm, ts);
        } catch (final Exception e) {
            LOG.warn("M99 unable to store HR", e);
        }
    }

    private void handleSpo2Sample(@NonNull final M99CustomApkProtocol.Sample sample) {
        if (sample.valueNum == null) return;
        final int spo2 = (int) Math.round(sample.valueNum);
        if (spo2 <= 0 || spo2 > 100) return;
        final long ts = sample.ts != null ? sample.ts : System.currentTimeMillis();
        try (DBHandler handler = GBApplication.acquireDB()) {
            final DaoSession session = handler.getDaoSession();
            final Device device = DBHelper.findDevice(getDevice(), session);
            final User user = DBHelper.getUser(session);
            if (device == null || user == null) return;
            new GenericSpo2SampleProvider(getDevice(), session).addSample(
                    new GenericSpo2Sample(ts, device.getId(), user.getId(), spo2));
            LOG.info("M99 SpO2 stored: {}% @{}", spo2, ts);
        } catch (final Exception e) {
            LOG.warn("M99 unable to store SpO2", e);
        }
    }

    private void handleStepsSample(@NonNull final M99CustomApkProtocol.Sample sample) {
        if (sample.valueNum == null) return;
        final int total = (int) Math.round(sample.valueNum);
        if (total < 0) return;
        final long ts = sample.ts != null ? sample.ts : System.currentTimeMillis();
        try (DBHandler handler = GBApplication.acquireDB()) {
            final DaoSession session = handler.getDaoSession();
            final Device device = DBHelper.findDevice(getDevice(), session);
            final User user = DBHelper.getUser(session);
            if (device == null || user == null) return;
            final Calendar midnight = GregorianCalendar.getInstance();
            midnight.setTimeInMillis(ts);
            midnight.set(Calendar.HOUR_OF_DAY, 0);
            midnight.set(Calendar.MINUTE, 0);
            midnight.set(Calendar.SECOND, 0);
            midnight.set(Calendar.MILLISECOND, 0);
            final long dayStart = midnight.getTimeInMillis();
            final GloryFitStepsSampleProvider provider = new GloryFitStepsSampleProvider(getDevice(), session);
            // Replace today's samples with absolute total (same pattern as Hisport)
            provider.getSampleDao().queryBuilder()
                    .where(
                            GloryFitStepsSampleDao.Properties.DeviceId.eq(device.getId()),
                            GloryFitStepsSampleDao.Properties.Timestamp.ge(dayStart),
                            GloryFitStepsSampleDao.Properties.Timestamp.le(ts)
                    )
                    .buildDelete()
                    .executeDeleteWithoutDetachingEntities();
            provider.addSample(new GloryFitStepsSample(dayStart, device.getId(), user.getId(), 0, 0, 0, 0, 0, 0, 0));
            provider.addSample(new GloryFitStepsSample(ts, device.getId(), user.getId(), total, 0, 0, 0, 0, 0, 0));
            LOG.info("M99 steps stored: {} @{}", total, ts);
        } catch (final Exception e) {
            LOG.warn("M99 unable to store steps", e);
        }
    }

    private void handleSleepStageSample(@NonNull final M99CustomApkProtocol.Sample sample) {
        final long ts = sample.ts != null ? sample.ts : System.currentTimeMillis();
        final int stage = resolveSleepStage(sample);
        if (stage < 0) {
            LOG.debug("M99 sleep_stage ignored: could not resolve stage value={} text={}", sample.valueNum, sample.valueText);
            return;
        }
        int durationMinutes = 0;
        if (sample.durationMs != null && sample.durationMs > 0) {
            durationMinutes = (int) Math.max(1L, Math.round(sample.durationMs / 60000.0));
        } else if (sample.endTs != null && sample.endTs > ts) {
            durationMinutes = (int) Math.max(1L, Math.round((sample.endTs - ts) / 60000.0));
        }
        // Duration 0 is tolerated; GB providers may normalize, but we keep best-effort.
        try (DBHandler handler = GBApplication.acquireDB()) {
            final DaoSession session = handler.getDaoSession();
            final Device device = DBHelper.findDevice(getDevice(), session);
            final User user = DBHelper.getUser(session);
            if (device == null || user == null) return;
            final GenericSleepStageSampleProvider provider = new GenericSleepStageSampleProvider(getDevice(), session);
            provider.addSample(new GenericSleepStageSample(ts, device.getId(), user.getId(), durationMinutes, stage));
            LOG.info("M99 sleep_stage stored: stage={} durationMin={} ts={} quality={}",
                    stage, durationMinutes, ts, sample.quality);
        } catch (final Exception e) {
            LOG.warn("M99 unable to store sleep_stage", e);
        }
    }

    private int resolveSleepStage(@NonNull final M99CustomApkProtocol.Sample sample) {
        // Prefer numeric stage code (ActivityKind code) if provided.
        if (sample.valueNum != null) {
            final int code = (int) Math.round(sample.valueNum);
            if (isKnownSleepStageCode(code)) return code;
        }
        String text = sample.valueText;
        if (text == null && sample.valueNum == null) {
            // Some senders may put stage name in state or raw-less text; be tolerant.
            text = sample.state;
        }
        if (text != null) {
            final String t = text.trim().toLowerCase(java.util.Locale.ROOT);
            if (t.equals("light_sleep") || t.equals("light") || t.equals("asleep_light")) return ActivityKind.LIGHT_SLEEP.getCode();
            if (t.equals("deep_sleep") || t.equals("deep") || t.equals("asleep_deep")) return ActivityKind.DEEP_SLEEP.getCode();
            if (t.equals("rem_sleep") || t.equals("rem") || t.equals("asleep_rem")) return ActivityKind.REM_SLEEP.getCode();
            if (t.equals("awake_sleep") || t.equals("awake") || t.equals("wake")) return ActivityKind.AWAKE_SLEEP.getCode();
        }
        return -1;
    }

    private boolean isKnownSleepStageCode(final int code) {
        return code == ActivityKind.LIGHT_SLEEP.getCode()
                || code == ActivityKind.DEEP_SLEEP.getCode()
                || code == ActivityKind.REM_SLEEP.getCode()
                || code == ActivityKind.AWAKE_SLEEP.getCode()
                || code == ActivityKind.SLEEP_ANY.getCode();
    }

    private void handleActivitySample(@NonNull final M99CustomApkProtocol.Sample sample) {
        final String type = sample.valueText != null ? sample.valueText : (sample.valueNum != null ? String.valueOf(sample.valueNum) : "unknown");
        LOG.info("M99 activity session: type={} state={} startTs={} endTs={} durationMs={} confidence={} source={}",
                type, sample.state, sample.startTs, sample.endTs, sample.durationMs, sample.source);
        // Minimal mapping: log only. A full mapping to GB activity/workout DB requires
        // a stable semantic model (ActivityKind/BaseActivitySummary) and is deferred.
    }

    // ---------------------------------------------------------------------
    // Notifications
    // ---------------------------------------------------------------------

    @Override
    public void onNotification(final NotificationSpec notificationSpec) {
        LOG.info("M99 onNotification called: spec={}", notificationSpec != null ? notificationSpec.getSourceAppId() : "null");
        if (notificationSpec == null) return;
        try {
            final String title = coalesce(notificationSpec.getTitle(), notificationSpec.getSubject(), notificationSpec.getSender(), "");
            final String body = coalesce(notificationSpec.getBody(), notificationSpec.getConversationBody(), "");
            final String sender = coalesce(notificationSpec.getSender(), notificationSpec.getConversationSender(), "");
            final String appId = coalesce(notificationSpec.getSourceAppId(), "");
            final String appName = coalesce(notificationSpec.getSourceName(), appId, "");
            final String category = notificationSpec.getType() != null ? notificationSpec.getType().name() : "";

            final String iconB64 = encodeNotificationIcon(notificationSpec);
            final String pictureB64 = encodeNotificationPicture(notificationSpec);

            final String jsonLine = M99CustomApkProtocol.buildNotification(
                    notificationSpec.getId(), title, body, sender, appId, appName, category, iconB64, pictureB64);
            sendJsonLine(jsonLine, "notification");
            LOG.info("M99 notification sent: id={} app={} title='{}' icon={} pic={}",
                    notificationSpec.getId(), appId, title, iconB64 != null, pictureB64 != null);
        } catch (final Exception e) {
            LOG.warn("M99 failed to send notification", e);
        }
    }

    @Nullable
    private String encodeNotificationIcon(@NonNull final NotificationSpec spec) {
        try {
            final Context context = getContext();
            if (context == null) return null;
            final String pkg = spec.getSourceAppId();
            if (pkg == null || pkg.isEmpty()) return null;
            final Drawable drawable = context.getPackageManager().getApplicationIcon(pkg);
            return encodeDrawable(drawable, MAX_ICON_PX, MAX_ICON_BYTES);
        } catch (final Exception e) {
            LOG.debug("M99 could not encode app icon: {}", e.getMessage());
            return null;
        }
    }

    @Nullable
    private String encodeNotificationPicture(@NonNull final NotificationSpec spec) {
        try {
            if (spec.getPicturePath() == null || spec.getPicturePath().isEmpty()) return null;
            Bitmap bmp = BitmapUtil.decodeFileUpright(spec.getPicturePath());
            if (bmp != null) {
                bmp = BitmapUtil.scaleWithMax(bmp, MAX_PICTURE_PX, MAX_PICTURE_PX);
            }
            if (bmp == null) return null;
            return encodeBitmap(bmp, MAX_PICTURE_BYTES);
        } catch (final Exception e) {
            LOG.debug("M99 could not encode picture: {}", e.getMessage());
            return null;
        }
    }

    @Nullable
    private String encodeDrawable(@Nullable final Drawable drawable, final int maxPx, final int maxBytes) {
        if (drawable == null) return null;
        final int w = Math.max(1, Math.min(maxPx, drawable.getIntrinsicWidth() > 0 ? drawable.getIntrinsicWidth() : maxPx));
        final int h = Math.max(1, Math.min(maxPx, drawable.getIntrinsicHeight() > 0 ? drawable.getIntrinsicHeight() : maxPx));
        final Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        final Canvas canvas = new Canvas(bmp);
        drawable.setBounds(0, 0, w, h);
        drawable.draw(canvas);
        return encodeBitmap(bmp, maxBytes);
    }

    @Nullable
    private String encodeBitmap(@NonNull final Bitmap bmp, final int maxBytes) {
        try {
            Bitmap scaled = bmp;
            int px = Math.max(bmp.getWidth(), bmp.getHeight());
            while (px > 16) {
                final ByteArrayOutputStream baos = new ByteArrayOutputStream();
                scaled.compress(Bitmap.CompressFormat.PNG, 90, baos);
                if (baos.size() <= maxBytes) {
                    return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
                }
                px = px / 2;
                final int nw = Math.max(16, scaled.getWidth() / 2);
                final int nh = Math.max(16, scaled.getHeight() / 2);
                final Bitmap next = Bitmap.createScaledBitmap(scaled, nw, nh, true);
                if (scaled != bmp) scaled.recycle();
                scaled = next;
            }
            final ByteArrayOutputStream baos = new ByteArrayOutputStream();
            scaled.compress(Bitmap.CompressFormat.PNG, 90, baos);
            if (scaled != bmp) scaled.recycle();
            if (baos.size() > maxBytes) return null;
            return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
        } catch (final Exception e) {
            LOG.debug("M99 bitmap encode failed: {}", e.getMessage());
            return null;
        }
    }

    private static String coalesce(final String... values) {
        if (values == null) return "";
        for (final String v : values) {
            if (v != null && !v.isEmpty()) return v;
        }
        return "";
    }

    // ---------------------------------------------------------------------
    // TX helpers
    // ---------------------------------------------------------------------

    public void sendCmd(@NonNull final String cmd) {
        try {
            final TransactionBuilder builder = performInitialized("m99_cmd_" + cmd);
            sendJson(builder, M99CustomApkProtocol.buildCmd(cmd), "cmd:" + cmd);
            builder.queue();
        } catch (final Exception e) {
            LOG.warn("M99 failed to send cmd {}", cmd, e);
        }
    }

    public void sendSyncReq(final long sinceId, final long sinceTs, final int limit, @Nullable final List<String> sensors) {
        try {
            final TransactionBuilder builder = performInitialized("m99_sync_req");
            sendJson(builder, M99CustomApkProtocol.buildSyncReq(sinceId, sinceTs, limit, sensors), "sync_req");
            builder.queue();
        } catch (final Exception e) {
            LOG.warn("M99 failed to send sync_req", e);
        }
    }

    public void sendSyncAck(final long ackedToId, final boolean ok) {
        try {
            final TransactionBuilder builder = performInitialized("m99_sync_ack");
            sendJson(builder, M99CustomApkProtocol.buildSyncAck(ackedToId, ok), "sync_ack");
            builder.queue();
        } catch (final Exception e) {
            LOG.warn("M99 failed to send sync_ack", e);
        }
    }

    private void sendJsonLine(@NonNull final String jsonLine, @NonNull final String label) {
        try {
            final TransactionBuilder builder = performInitialized("m99_" + label);
            sendJson(builder, jsonLine, label);
            builder.queue();
        } catch (final Exception e) {
            LOG.warn("M99 failed to send {}", label, e);
        }
    }

    @Override
    public boolean useAutoConnect() {
        return true;
    }

    @Nullable
    private String safeBuildCmd(@NonNull final String cmd) {
        try {
            return M99CustomApkProtocol.buildCmd(cmd);
        } catch (final JSONException e) {
            LOG.error("M99 failed to build cmd {}", cmd, e);
            return null;
        }
    }

    private void sendJson(@NonNull final TransactionBuilder builder, @Nullable final String jsonLine, @NonNull final String label) {
        if (jsonLine == null || jsonLine.isEmpty()) {
            LOG.warn("M99 skipping empty JSON send for {}", label);
            return;
        }
        if (rxWriteCharacteristic == null) {
            LOG.warn("M99 cannot send {}, RX characteristic not available", label);
            return;
        }
        final byte[] bytes = jsonLine.getBytes(StandardCharsets.UTF_8);
        LOG.debug("M99 TX {} ({} bytes): {}", label, bytes.length, jsonLine.trim());
        builder.writeChunkedData(rxWriteCharacteristic, bytes, builder.getMaxWriteChunk());
    }

    @Nullable
    public JSONObject getLastCaps() {
        return lastCaps;
    }
}
