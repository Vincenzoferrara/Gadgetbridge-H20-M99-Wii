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
package nodomain.freeyourgadget.gadgetbridge.devices.m99_custom_apk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Minimal JSON-line protocol parser/encoder for Gadgetbridge Watch Protocol v0.
 *
 * <p>Capability-based and graceful: unknown fields/types are ignored where possible.</p>
 */
public class M99CustomApkProtocol {

    private static final Logger LOG = LoggerFactory.getLogger(M99CustomApkProtocol.class);

    private final StringBuilder lineBuffer = new StringBuilder();

    public static final class ParsedMessage {
        public final JSONObject envelope;
        public final int version;
        @NonNull public final String type;
        @Nullable public final String msgId;
        @Nullable public final String src;
        @NonNull public final JSONObject payload;

        ParsedMessage(final JSONObject envelope, final int version, @NonNull final String type,
                      @Nullable final String msgId, @Nullable final String src, @NonNull final JSONObject payload) {
            this.envelope = envelope;
            this.version = version;
            this.type = type;
            this.msgId = msgId;
            this.src = src;
            this.payload = payload;
        }
    }

    public static final class Sample {
        @Nullable public final String sensor;
        @Nullable public final Long ts;
        @Nullable public final Double valueNum;
        @Nullable public final String valueText;
        @Nullable public final String unit;
        @Nullable public final String quality;
        @Nullable public final String source;
        @Nullable public final Long startTs;
        @Nullable public final Long endTs;
        @Nullable public final Long durationMs;
        @Nullable public final String state;

        Sample(@Nullable final String sensor, @Nullable final Long ts, @Nullable final Double valueNum,
               @Nullable final String valueText, @Nullable final String unit,
               @Nullable final String quality, @Nullable final String source) {
            this(sensor, ts, valueNum, valueText, unit, quality, source, null, null, null, null);
        }

        Sample(@Nullable final String sensor, @Nullable final Long ts, @Nullable final Double valueNum,
               @Nullable final String valueText, @Nullable final String unit,
               @Nullable final String quality, @Nullable final String source,
               @Nullable final Long startTs, @Nullable final Long endTs,
               @Nullable final Long durationMs, @Nullable final String state) {
            this.sensor = sensor;
            this.ts = ts;
            this.valueNum = valueNum;
            this.valueText = valueText;
            this.unit = unit;
            this.quality = quality;
            this.source = source;
            this.startTs = startTs;
            this.endTs = endTs;
            this.durationMs = durationMs;
            this.state = state;
        }
    }

    /**
     * Feed raw NUS bytes/chars and return any complete parsed JSON messages.
     * Lines are split by '\n'; '\r' is ignored.
     */
    @NonNull
    public List<ParsedMessage> consume(@NonNull final String chunk) {
        if (chunk.isEmpty()) {
            return Collections.emptyList();
        }
        lineBuffer.append(chunk);
        List<ParsedMessage> out = null;
        int nl;
        while ((nl = indexOfNewline(lineBuffer)) >= 0) {
            String line = lineBuffer.substring(0, nl).trim();
            // Remove consumed line including newline; also handle \r\n
            int consumeEnd = nl + 1;
            lineBuffer.delete(0, consumeEnd);
            if (line.isEmpty()) {
                continue;
            }
            final ParsedMessage msg = parseLine(line);
            if (msg != null) {
                if (out == null) {
                    out = new ArrayList<>();
                }
                out.add(msg);
            }
        }
        return out != null ? out : Collections.emptyList();
    }

    private static int indexOfNewline(final StringBuilder sb) {
        for (int i = 0; i < sb.length(); i++) {
            if (sb.charAt(i) == '\n') {
                return i;
            }
        }
        return -1;
    }

    @Nullable
    public static ParsedMessage parseLine(@NonNull final String line) {
        final String trimmed = line.trim();
        if (trimmed.isEmpty() || trimmed.charAt(0) != '{') {
            LOG.debug("M99 ignoring non-JSON line: {}", trimmed);
            return null;
        }
        try {
            final JSONObject obj = new JSONObject(trimmed);
            final int version = obj.optInt(M99CustomApkConstants.FIELD_V, -1);
            final String type = obj.optString(M99CustomApkConstants.FIELD_TYPE, "").trim();
            if (type.isEmpty()) {
                LOG.warn("M99 message missing type: {}", trimmed);
                return null;
            }
            if (version != M99CustomApkConstants.PROTOCOL_VERSION) {
                LOG.warn("M99 unsupported protocol version {} for type {}: ignoring message", version, type);
                return null;
            }
            final String msgId = obj.has(M99CustomApkConstants.FIELD_MSG_ID)
                    ? obj.optString(M99CustomApkConstants.FIELD_MSG_ID, null) : null;
            final String src = obj.has(M99CustomApkConstants.FIELD_SRC)
                    ? obj.optString(M99CustomApkConstants.FIELD_SRC, null) : null;
            final JSONObject payload = obj.optJSONObject(M99CustomApkConstants.FIELD_PAYLOAD);
            return new ParsedMessage(obj, version, type, msgId, src, payload != null ? payload : new JSONObject());
        } catch (final JSONException e) {
            LOG.warn("M99 failed to parse JSON line: {}", trimmed, e);
            return null;
        }
    }

    @NonNull
    public static Sample parseSample(@NonNull final JSONObject payload) {
        final String sensor = optStringOrNull(payload, M99CustomApkConstants.PAYLOAD_SENSOR);
        final Long ts = payload.has(M99CustomApkConstants.FIELD_TS) ? payload.optLong(M99CustomApkConstants.FIELD_TS) : null;
        final String unit = optStringOrNull(payload, M99CustomApkConstants.PAYLOAD_UNIT);
        final String quality = optStringOrNull(payload, "quality");
        final String source = optStringOrNull(payload, "source");

        Double valueNum = null;
        String valueText = null;
        if (payload.has(M99CustomApkConstants.PAYLOAD_VALUE)) {
            final Object v = payload.opt(M99CustomApkConstants.PAYLOAD_VALUE);
            if (v instanceof Number) {
                valueNum = ((Number) v).doubleValue();
            } else if (v != null && !(v instanceof JSONObject) && !(v instanceof JSONArray)) {
                valueText = String.valueOf(v);
                try {
                    valueNum = Double.parseDouble(valueText);
                } catch (final NumberFormatException ignored) {
                    // keep text-only value
                }
            }
        }
        final JSONObject raw = payload.optJSONObject("raw");
        Long startTs = payload.has("start_ts") ? Long.valueOf(payload.optLong("start_ts")) : null;
        Long endTs = payload.has("end_ts") ? Long.valueOf(payload.optLong("end_ts")) : null;
        Long durationMs = payload.has("duration_ms") ? Long.valueOf(payload.optLong("duration_ms")) : null;
        final String state = optStringOrNull(payload, "state");
        // Sleep/derived samples may carry timing in raw or as duration_sec
        if (endTs == null && raw != null && raw.has("end_ts")) {
            endTs = Long.valueOf(raw.optLong("end_ts"));
        }
        if (startTs == null && raw != null && raw.has("start_ts")) {
            startTs = Long.valueOf(raw.optLong("start_ts"));
        }
        if (durationMs == null && payload.has("duration_sec")) {
            durationMs = Long.valueOf(payload.optLong("duration_sec") * 1000L);
        }
        if (durationMs == null && raw != null && raw.has("duration_sec")) {
            durationMs = Long.valueOf(raw.optLong("duration_sec") * 1000L);
        }
        if (durationMs == null && startTs != null && endTs != null && endTs >= startTs) {
            durationMs = Long.valueOf(endTs - startTs);
        }
        if (durationMs == null && ts != null && endTs != null && endTs >= ts) {
            durationMs = Long.valueOf(endTs - ts);
        }
        return new Sample(sensor, ts, valueNum, valueText, unit, quality, source, startTs, endTs, durationMs, state);
    }

    @NonNull
    public static List<Sample> parseSampleBatch(@NonNull final JSONObject payload) {
        final JSONArray samples = payload.optJSONArray(M99CustomApkConstants.PAYLOAD_SAMPLES);
        if (samples == null) {
            return Collections.emptyList();
        }
        final List<Sample> out = new ArrayList<>(samples.length());
        for (int i = 0; i < samples.length(); i++) {
            final JSONObject s = samples.optJSONObject(i);
            if (s == null) {
                LOG.debug("M99 sample_batch entry {} is not an object, skipping", i);
                continue;
            }
            out.add(parseSample(s));
        }
        return out;
    }

    @NonNull
    public static JSONObject buildEnvelope(@NonNull final String type, @Nullable final JSONObject payload) throws JSONException {
        final JSONObject obj = new JSONObject();
        obj.put(M99CustomApkConstants.FIELD_V, M99CustomApkConstants.PROTOCOL_VERSION);
        obj.put(M99CustomApkConstants.FIELD_TYPE, type);
        obj.put(M99CustomApkConstants.FIELD_MSG_ID, UUID.randomUUID().toString());
        obj.put(M99CustomApkConstants.FIELD_TS, System.currentTimeMillis());
        obj.put(M99CustomApkConstants.FIELD_SRC, M99CustomApkConstants.SRC_PHONE);
        obj.put(M99CustomApkConstants.FIELD_PAYLOAD, payload != null ? payload : new JSONObject());
        return obj;
    }

    @NonNull
    public static String encodeLine(@NonNull final JSONObject envelope) {
        return envelope.toString() + "\n";
    }

    @NonNull
    public static String buildCmd(@NonNull final String cmd) throws JSONException {
        final JSONObject payload = new JSONObject();
        payload.put(M99CustomApkConstants.PAYLOAD_CMD, cmd);
        return encodeLine(buildEnvelope(M99CustomApkConstants.TYPE_CMD, payload));
    }

    @NonNull
    public static String buildSyncReq(final long sinceId, final long sinceTs, final int limit, @Nullable final List<String> sensors) throws JSONException {
        final JSONObject payload = new JSONObject();
        payload.put("since_id", sinceId);
        payload.put("since_ts", sinceTs);
        payload.put("limit", limit);
        if (sensors != null) {
            final JSONArray arr = new JSONArray();
            for (final String s : sensors) {
                arr.put(s);
            }
            payload.put("sensors", arr);
        }
        return encodeLine(buildEnvelope(M99CustomApkConstants.TYPE_SYNC_REQ, payload));
    }

    @NonNull
    public static String buildSyncAck(final long ackedToId, final boolean ok) throws JSONException {
        final JSONObject payload = new JSONObject();
        payload.put("acked_to_id", ackedToId);
        payload.put(M99CustomApkConstants.PAYLOAD_OK, ok);
        return encodeLine(buildEnvelope(M99CustomApkConstants.TYPE_SYNC_ACK, payload));
    }

    @NonNull
    public static String buildNotification(final int id,
                                           @Nullable final String title,
                                           @Nullable final String body,
                                           @Nullable final String sender,
                                           @Nullable final String appId,
                                           @Nullable final String appName,
                                           @Nullable final String category,
                                           @Nullable final String iconB64,
                                           @Nullable final String pictureB64) throws JSONException {
        final JSONObject payload = new JSONObject();
        payload.put(M99CustomApkConstants.PAYLOAD_ID, id);
        if (title != null) payload.put(M99CustomApkConstants.PAYLOAD_TITLE, title);
        if (body != null) payload.put(M99CustomApkConstants.PAYLOAD_BODY, body);
        if (sender != null) payload.put(M99CustomApkConstants.PAYLOAD_SENDER, sender);
        if (appId != null) payload.put(M99CustomApkConstants.PAYLOAD_APP_ID, appId);
        if (appName != null) payload.put(M99CustomApkConstants.PAYLOAD_APP_NAME, appName);
        if (category != null) payload.put(M99CustomApkConstants.PAYLOAD_CATEGORY, category);
        if (iconB64 != null) payload.put(M99CustomApkConstants.PAYLOAD_ICON_B64, iconB64);
        if (pictureB64 != null) payload.put(M99CustomApkConstants.PAYLOAD_PICTURE_B64, pictureB64);
        return encodeLine(buildEnvelope(M99CustomApkConstants.TYPE_NOTIFICATION, payload));
    }

    @Nullable
    private static String optStringOrNull(@NonNull final JSONObject obj, @NonNull final String key) {
        if (!obj.has(key) || obj.isNull(key)) {
            return null;
        }
        final String v = obj.optString(key, null);
        if (v == null) {
            return null;
        }
        final String trimmed = v.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static String safeType(@Nullable final ParsedMessage msg) {
        return msg == null ? "<null>" : msg.type.toLowerCase(Locale.ROOT);
    }
}
