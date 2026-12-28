package com.gstuek.speakernfc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class TagParserTest {

    // Build one NDEF record (short or long form).
    static byte[] record(boolean mb, boolean me, int tnf, String type, String id, byte[] payload) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        boolean sr = payload.length < 256;
        boolean il = id != null;
        int h = (mb ? 0x80 : 0) | (me ? 0x40 : 0) | (sr ? 0x10 : 0) | (il ? 0x08 : 0) | tnf;
        o.write(h);
        byte[] t = type.getBytes(StandardCharsets.US_ASCII);
        o.write(t.length);
        if (sr) {
            o.write(payload.length);
        } else {
            o.write(payload.length >>> 24); o.write(payload.length >>> 16);
            o.write(payload.length >>> 8); o.write(payload.length);
        }
        byte[] idb = il ? id.getBytes(StandardCharsets.US_ASCII) : new byte[0];
        if (il) o.write(idb.length);
        o.write(t, 0, t.length);
        o.write(idb, 0, idb.length);
        o.write(payload, 0, payload.length);
        return o.toByteArray();
    }

    static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }

    // ep.oob payload for address 00:1D:BA:12:34:56, name SRS-X2, class 240414 (audio).
    static byte[] epOob() {
        byte[] name = "SRS-X2".getBytes(StandardCharsets.UTF_8);
        byte[] body = concat(
                new byte[]{0x56, 0x34, 0x12, (byte) 0xBA, 0x1D, 0x00},     // address, reversed
                new byte[]{(byte) (name.length + 1), 0x09}, name,          // complete local name
                new byte[]{0x04, 0x0D, 0x14, 0x04, 0x24});                 // class of device
        int len = body.length + 2;
        return concat(new byte[]{(byte) len, (byte) (len >> 8)}, body);
    }

    @Test
    public void readsPlainBluetoothRecord() {
        byte[] msg = record(true, true, 2, TagParser.MIME_BT_EP_OOB, null, epOob());
        TagParser.Result r = TagParser.analyze(msg);
        assertNull(r.error);
        assertEquals(1, r.records.size());
        assertNotNull(r.bt);
        assertEquals("00:1D:BA:12:34:56", r.bt.address);
        assertEquals("SRS-X2", r.bt.name);
        assertEquals("240414", r.bt.deviceClass);
    }

    @Test
    public void readsHandoverSelectMessage() {
        byte[] ac = record(true, true, 1, "ac", null, new byte[]{0x01, 0x01, '0', 0x00});
        byte[] hsPayload = concat(new byte[]{0x12}, ac);
        byte[] msg = concat(
                record(true, false, 1, "Hs", null, hsPayload),
                record(false, true, 2, TagParser.MIME_BT_EP_OOB, "0", epOob()));
        TagParser.Result r = TagParser.analyze(msg);
        assertNull(r.error);
        assertEquals(2, r.records.size());
        assertEquals("00:1D:BA:12:34:56", r.bt.address);
        assertTrue(r.report.toString().contains("handover select, version 1.2"));
        assertTrue(r.report.toString().contains("record id \"0\", power active"));
    }

    @Test
    public void readsLowEnergyRecord() {
        byte[] p = concat(
                new byte[]{0x08, 0x1B, 0x66, 0x55, 0x44, 0x33, 0x22, 0x11, 0x00}, // LE address + type
                new byte[]{0x02, 0x1C, 0x00},                                      // role
                new byte[]{0x04, 0x09, 'B', 'u', 'd'});
        byte[] msg = record(true, true, 2, TagParser.MIME_BT_LE_OOB, null, p);
        TagParser.Result r = TagParser.analyze(msg);
        assertEquals("11:22:33:44:55:66", r.bt.address);
        assertEquals("Bud", r.bt.name);
        assertTrue(r.bt.lowEnergy);
    }

    @Test
    public void findsAddressWrittenAsText() {
        byte[] text = concat(new byte[]{0x02, 'e', 'n'},
                "BT 00-1d-ba-aa-bb-cc".getBytes(StandardCharsets.UTF_8));
        byte[] msg = record(true, true, 1, "T", null, text);
        TagParser.Result r = TagParser.analyze(msg);
        assertEquals("00:1D:BA:AA:BB:CC", r.bt.address);
        assertTrue(r.report.toString().contains("text: BT 00-1d-ba-aa-bb-cc"));
    }

    @Test
    public void readsLongRecordAndUri() {
        byte[] big = new byte[300];
        big[0] = 0x04; // https://
        byte[] host = "example.com/x".getBytes(StandardCharsets.UTF_8);
        System.arraycopy(host, 0, big, 1, host.length);
        byte[] msg = record(true, true, 1, "U", null, big);
        TagParser.Result r = TagParser.analyze(msg);
        assertNull(r.error);
        assertEquals(1, r.records.size());
        assertEquals(300, r.records.get(0).payload.length);
        assertTrue(r.report.toString().contains("link: https://example.com/x"));
        assertNull(r.bt);
    }

    @Test
    public void brokenMessageDoesNotCrash() {
        byte[] msg = new byte[]{(byte) 0xD2, 0x20, 0x40, 'a', 'p'};
        TagParser.Result r = TagParser.analyze(msg);
        assertNotNull(r.error);
        assertNull(r.bt);
    }

    @Test
    public void emptyAndNullInput() {
        assertNull(TagParser.analyze(new byte[0]).bt);
        assertNull(TagParser.analyze(null).bt);
        assertNull(TagParser.parseEpOob(new byte[]{1, 2, 3}));
    }

    @Test
    public void wrongLengthFieldStillGivesAddress() {
        byte[] p = epOob();
        p[0] = 0; p[1] = 0; // some tags leave the length at zero
        TagParser.BtInfo bt = TagParser.parseEpOob(p);
        assertEquals("00:1D:BA:12:34:56", bt.address);
        assertEquals("SRS-X2", bt.name);
    }

    @Test
    public void addressCheck() {
        assertTrue(TagParser.isValidAddress("00:1D:BA:12:34:56"));
        assertTrue(!TagParser.isValidAddress("00:1D:BA:12:34"));
    }
}
