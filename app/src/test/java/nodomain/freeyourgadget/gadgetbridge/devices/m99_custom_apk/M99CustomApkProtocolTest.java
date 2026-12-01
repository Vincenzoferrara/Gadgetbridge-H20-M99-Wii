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

import static org.junit.Assert.*;

import org.json.JSONObject;
import org.junit.Test;

import java.util.List;

public class M99CustomApkProtocolTest {

    @Test
    public void parseCapsMessage() {
        final String line = "{\"v\":0,\"type\":\"caps\",\"msg_id\":\"c1\",\"ts\":1,\"src\":\"watch\"," +
                "\"payload\":{\"device\":\"Gadgetbridge Watch\",\"model\":\"M99\",\"fw\":\"0.1.0\"," +
                "\"capabilities\":{\"battery\":{\"supported\":true},\"heart_rate\":{\"supported\":true}}}}";
        final M99CustomApkProtocol.ParsedMessage msg = M99CustomApkProtocol.parseLine(line);
        assertNotNull(msg);
        assertEquals(0, msg.version);
        assertEquals("caps", msg.type);
        assertEquals("c1", msg.msgId);
        assertEquals("watch", msg.src);
        assertEquals("M99", msg.payload.optString("model"));
        assertTrue(msg.payload.optJSONObject("capabilities").optJSONObject("battery").optBoolean("supported"));
    }

    @Test
    public void parseSampleAndBatch() {
        final String sampleLine = "{\"v\":0,\"type\":\"sample\",\"msg_id\":\"s1\",\"ts\":1717200000000,\"src\":\"watch\"," +
                "\"payload\":{\"sensor\":\"heart_rate\",\"ts\":1717200000000,\"value\":72,\"unit\":\"bpm\",\"quality\":\"ok\",\"source\":\"sensor_manager\"}}";
        final M99CustomApkProtocol.ParsedMessage sampleMsg = M99CustomApkProtocol.parseLine(sampleLine);
        assertNotNull(sampleMsg);
        final M99CustomApkProtocol.Sample sample = M99CustomApkProtocol.parseSample(sampleMsg.payload);
        assertEquals("heart_rate", sample.sensor);
        assertEquals(Double.valueOf(72.0), sample.valueNum);
        assertEquals("bpm", sample.unit);

        final String batchLine = "{\"v\":0,\"type\":\"sample_batch\",\"msg_id\":\"b1\",\"ts\":2,\"src\":\"watch\"," +
                "\"payload\":{\"from_id\":1,\"to_id\":2,\"count\":2,\"has_more\":false,\"samples\":[" +
                "{\"id\":1,\"sensor\":\"steps\",\"ts\":1,\"value\":1234,\"unit\":\"count\"}," +
                "{\"id\":2,\"sensor\":\"battery\",\"ts\":2,\"value\":88,\"unit\":\"%\"}" +
                "]}}";
        final M99CustomApkProtocol.ParsedMessage batchMsg = M99CustomApkProtocol.parseLine(batchLine);
        assertNotNull(batchMsg);
        final List<M99CustomApkProtocol.Sample> samples = M99CustomApkProtocol.parseSampleBatch(batchMsg.payload);
        assertEquals(2, samples.size());
        assertEquals("steps", samples.get(0).sensor);
        assertEquals(Double.valueOf(1234.0), samples.get(0).valueNum);
        assertEquals("battery", samples.get(1).sensor);
        assertEquals(Double.valueOf(88.0), samples.get(1).valueNum);
    }

    @Test
    public void consumeBuffersLinesAndIgnoresInvalid() {
        final M99CustomApkProtocol protocol = new M99CustomApkProtocol();
        final List<M99CustomApkProtocol.ParsedMessage> none = protocol.consume("{\"v\":0,\"type\":\"ping\"");
        assertTrue(none.isEmpty());

        final List<M99CustomApkProtocol.ParsedMessage> msgs = protocol.consume(",\"msg_id\":\"p1\",\"ts\":1,\"src\":\"watch\",\"payload\":{}}\nnot-json\n{\"v\":0,\"type\":\"pong\",\"msg_id\":\"p2\",\"ts\":2,\"src\":\"watch\",\"payload\":{}}\n");
        assertEquals(2, msgs.size());
        assertEquals("ping", msgs.get(0).type);
        assertEquals("pong", msgs.get(1).type);
    }

    @Test
    public void buildCmdAndSyncAck() throws Exception {
        final String cmdLine = M99CustomApkProtocol.buildCmd(M99CustomApkConstants.CMD_GET_CAPS);
        final M99CustomApkProtocol.ParsedMessage cmd = M99CustomApkProtocol.parseLine(cmdLine);
        assertNotNull(cmd);
        assertEquals("cmd", cmd.type);
        assertEquals(M99CustomApkConstants.CMD_GET_CAPS, cmd.payload.optString("cmd"));
        assertEquals(M99CustomApkConstants.SRC_PHONE, cmd.src);

        final String ackLine = M99CustomApkProtocol.buildSyncAck(42L, true);
        final M99CustomApkProtocol.ParsedMessage ack = M99CustomApkProtocol.parseLine(ackLine);
        assertNotNull(ack);
        assertEquals("sync_ack", ack.type);
        assertEquals(42L, ack.payload.optLong("acked_to_id"));
        assertTrue(ack.payload.optBoolean("ok"));
    }

    @Test
    public void unsupportedVersionOrMissingTypeIgnored() {
        assertNull(M99CustomApkProtocol.parseLine("{\"v\":1,\"type\":\"caps\",\"payload\":{}}"));
        assertNull(M99CustomApkProtocol.parseLine("{\"v\":0,\"payload\":{}}"));
        assertNull(M99CustomApkProtocol.parseLine("garbage"));
    }
}
