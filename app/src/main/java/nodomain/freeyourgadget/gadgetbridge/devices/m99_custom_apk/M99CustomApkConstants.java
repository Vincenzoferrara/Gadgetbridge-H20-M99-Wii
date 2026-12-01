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

import java.util.UUID;

/**
 * Constants for the provisional M99_CUSTOM_APK device (custom watch APK speaking
 * Gadgetbridge Watch Protocol v0 over Nordic UART Service).
 *
 * <p>Spec: gadgetbridge-watch/docs/protocol_v0.md</p>
 */
public final class M99CustomApkConstants {

    private M99CustomApkConstants() {
        // utility class
    }

    // Nordic UART Service (NUS)
    public static final UUID UUID_SERVICE_NUS = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e");
    // Phone/GB -> watch (write / write-without-response)
    public static final UUID UUID_CHARACTERISTIC_NUS_RX = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e");
    // Watch -> phone/GB (notify)
    public static final UUID UUID_CHARACTERISTIC_NUS_TX = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e");

    public static final int PROTOCOL_VERSION = 0;

    // Envelope fields
    public static final String FIELD_V = "v";
    public static final String FIELD_TYPE = "type";
    public static final String FIELD_MSG_ID = "msg_id";
    public static final String FIELD_TS = "ts";
    public static final String FIELD_SRC = "src";
    public static final String FIELD_PAYLOAD = "payload";

    // Message types
    public static final String TYPE_HELLO = "hello";
    public static final String TYPE_CAPS = "caps";
    public static final String TYPE_SAMPLE = "sample";
    public static final String TYPE_SAMPLE_BATCH = "sample_batch";
    public static final String TYPE_SYNC_REQ = "sync_req";
    public static final String TYPE_SYNC_ACK = "sync_ack";
    public static final String TYPE_CMD = "cmd";
    public static final String TYPE_CMD_ACK = "cmd_ack";
    public static final String TYPE_ERROR = "error";
    public static final String TYPE_PING = "ping";
    public static final String TYPE_PONG = "pong";
    public static final String TYPE_CHUNK = "chunk";
    public static final String TYPE_NOTIFICATION = "notification";

    // Payload fields
    public static final String PAYLOAD_CMD = "cmd";
    public static final String PAYLOAD_SENSOR = "sensor";
    public static final String PAYLOAD_VALUE = "value";
    public static final String PAYLOAD_UNIT = "unit";
    public static final String PAYLOAD_SAMPLES = "samples";
    public static final String PAYLOAD_CAPABILITIES = "capabilities";
    public static final String PAYLOAD_FOR = "for";
    public static final String PAYLOAD_OK = "ok";
    public static final String PAYLOAD_CODE = "code";
    public static final String PAYLOAD_MESSAGE = "message";
    // Notification payload
    public static final String PAYLOAD_ID = "id";
    public static final String PAYLOAD_TITLE = "title";
    public static final String PAYLOAD_BODY = "body";
    public static final String PAYLOAD_SENDER = "sender";
    public static final String PAYLOAD_APP_ID = "app_id";
    public static final String PAYLOAD_APP_NAME = "app_name";
    public static final String PAYLOAD_CATEGORY = "category";
    public static final String PAYLOAD_ICON_B64 = "icon_b64";
    public static final String PAYLOAD_PICTURE_B64 = "picture_b64";

    // Commands (phone -> watch)
    public static final String CMD_GET_CAPS = "get_caps";
    public static final String CMD_PING = "ping";
    public static final String CMD_SET_REALTIME = "set_realtime";

    // Source values
    public static final String SRC_PHONE = "phone";
    public static final String SRC_WATCH = "watch";
}
