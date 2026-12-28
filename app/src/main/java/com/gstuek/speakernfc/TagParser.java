package com.gstuek.speakernfc;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads an NDEF message (the bytes stored on an NFC tag) and looks for a
 * Bluetooth speaker in it. Plain Java with no Android classes, so it can be
 * unit tested on any computer.
 *
 * Handles:
 *  - Bluetooth "connection handover" (Handover Select record "Hs")
 *  - application/vnd.bluetooth.ep.oob (classic Bluetooth, used by most speakers)
 *  - application/vnd.bluetooth.le.oob (Bluetooth Low Energy)
 *  - a fallback that finds an address written as text, like 00:11:22:AA:BB:CC
 */
public final class TagParser {

    public static final String MIME_BT_EP_OOB = "application/vnd.bluetooth.ep.oob";
    public static final String MIME_BT_LE_OOB = "application/vnd.bluetooth.le.oob";

    private static final Pattern MAC_TEXT =
            Pattern.compile("([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}");

    private TagParser() {}

    /** One NDEF record. */
    public static final class Record {
        public int tnf;
        public byte[] type = new byte[0];
        public byte[] id = new byte[0];
        public byte[] payload = new byte[0];

        public String typeString() {
            return new String(type, StandardCharsets.US_ASCII);
        }
    }

    /** What we found about the speaker. */
    public static final class BtInfo {
        public String address;      // AA:BB:CC:DD:EE:FF
        public String name;         // may be null
        public String deviceClass;  // hex, may be null
        public String source;       // which record it came from
        public boolean lowEnergy;
    }

    /** Full result of reading a tag. */
    public static final class Result {
        public final List<Record> records = new ArrayList<>();
        public final StringBuilder report = new StringBuilder();
        public BtInfo bt;
        public String error;
    }

    // ------------------------------------------------------------------
    // NDEF record parsing

    public static List<Record> parseRecords(byte[] data) {
        List<Record> out = new ArrayList<>();
        if (data == null) return out;
        int i = 0;
        Record chunkHead = null;
        java.io.ByteArrayOutputStream chunkBuf = null;
        while (i < data.length) {
            int header = data[i++] & 0xFF;
            boolean me = (header & 0x40) != 0;
            boolean cf = (header & 0x20) != 0;
            boolean sr = (header & 0x10) != 0;
            boolean il = (header & 0x08) != 0;
            int tnf = header & 0x07;

            int typeLen = need(data, i, 1)[0] & 0xFF; i += 1;
            long payloadLen;
            if (sr) {
                payloadLen = need(data, i, 1)[0] & 0xFF; i += 1;
            } else {
                byte[] b = need(data, i, 4); i += 4;
                payloadLen = ((long) (b[0] & 0xFF) << 24) | ((b[1] & 0xFF) << 16)
                        | ((b[2] & 0xFF) << 8) | (b[3] & 0xFF);
            }
            if (payloadLen > data.length) throw new IllegalArgumentException("payload too long");
            int idLen = 0;
            if (il) { idLen = need(data, i, 1)[0] & 0xFF; i += 1; }
            byte[] type = need(data, i, typeLen); i += typeLen;
            byte[] id = need(data, i, idLen); i += idLen;
            byte[] payload = need(data, i, (int) payloadLen); i += (int) payloadLen;

            if (chunkHead != null) {
                // middle or last chunk
                chunkBuf.write(payload, 0, payload.length);
                if (!cf) {
                    chunkHead.payload = chunkBuf.toByteArray();
                    out.add(chunkHead);
                    chunkHead = null;
                    chunkBuf = null;
                }
            } else {
                Record r = new Record();
                r.tnf = tnf;
                r.type = type;
                r.id = id;
                r.payload = payload;
                if (cf) {
                    chunkHead = r;
                    chunkBuf = new java.io.ByteArrayOutputStream();
                    chunkBuf.write(payload, 0, payload.length);
                } else {
                    out.add(r);
                }
            }
            if (me && chunkHead == null) break;
        }
        if (chunkHead != null) {
            chunkHead.payload = chunkBuf.toByteArray();
            out.add(chunkHead);
        }
        return out;
    }

    private static byte[] need(byte[] data, int start, int len) {
        if (len < 0 || start + len > data.length) {
            throw new IllegalArgumentException("message ends early at byte " + start);
        }
        byte[] b = new byte[len];
        System.arraycopy(data, start, b, 0, len);
        return b;
    }

    // ------------------------------------------------------------------
    // Main entry

    public static Result analyze(byte[] ndefBytes) {
        Result res = new Result();
        try {
            res.records.addAll(parseRecords(ndefBytes));
        } catch (RuntimeException e) {
            res.error = "Could not split the message into records: " + e.getMessage();
            res.report.append(res.error).append('\n');
        }

        int n = 0;
        for (Record r : res.records) {
            n++;
            res.report.append("Record ").append(n).append(": ").append(tnfName(r.tnf));
            if (r.type.length > 0) res.report.append(", type \"").append(printable(r.type)).append('"');
            if (r.id.length > 0) res.report.append(", id \"").append(printable(r.id)).append('"');
            res.report.append(", ").append(r.payload.length).append(" bytes\n");
            describe(r, res);
            res.report.append("  raw: ").append(hex(r.payload)).append('\n');
        }

        if (res.bt == null) {
            // Last try: an address written as plain text anywhere on the tag.
            String m = findMacText(ndefBytes);
            if (m != null) {
                BtInfo bt = new BtInfo();
                bt.address = m;
                bt.source = "address found as text";
                res.bt = bt;
            }
        }
        return res;
    }

    private static void describe(Record r, Result res) {
        String type = r.typeString();
        switch (r.tnf) {
            case 1: // well known
                if (type.equals("T")) {
                    res.report.append("  text: ").append(decodeText(r.payload)).append('\n');
                } else if (type.equals("U")) {
                    res.report.append("  link: ").append(decodeUri(r.payload)).append('\n');
                } else if (type.equals("Hs") || type.equals("Hr")) {
                    describeHandover(r, res);
                } else if (type.equals("ac")) {
                    res.report.append("  alternative carrier\n");
                } else if (type.equals("Sp")) {
                    res.report.append("  smart poster:\n");
                    try {
                        for (Record inner : parseRecords(r.payload)) {
                            res.report.append("    - ").append(tnfName(inner.tnf))
                                    .append(" \"").append(printable(inner.type)).append("\"\n");
                            if (inner.tnf == 1 && "U".equals(inner.typeString())) {
                                res.report.append("      link: ").append(decodeUri(inner.payload)).append('\n');
                            } else if (inner.tnf == 1 && "T".equals(inner.typeString())) {
                                res.report.append("      text: ").append(decodeText(inner.payload)).append('\n');
                            }
                        }
                    } catch (RuntimeException e) {
                        res.report.append("    (could not read inside)\n");
                    }
                }
                break;
            case 2: // MIME
                String mime = type.toLowerCase(Locale.ROOT);
                if (mime.equals(MIME_BT_EP_OOB)) {
                    BtInfo bt = parseEpOob(r.payload);
                    report(bt, "Bluetooth (classic) pairing data", res);
                } else if (mime.equals(MIME_BT_LE_OOB)) {
                    BtInfo bt = parseLeOob(r.payload);
                    report(bt, "Bluetooth Low Energy pairing data", res);
                } else if (mime.startsWith("text/")) {
                    res.report.append("  text: ")
                            .append(new String(r.payload, StandardCharsets.UTF_8)).append('\n');
                }
                break;
            case 3: // absolute URI
                res.report.append("  uri: ").append(printable(r.type)).append('\n');
                break;
            case 4: // external
                res.report.append("  external type (app specific)\n");
                break;
            default:
                break;
        }
    }

    private static void report(BtInfo bt, String label, Result res) {
        if (bt == null) {
            res.report.append("  ").append(label).append(": could not read the address\n");
            return;
        }
        bt.source = label;
        res.report.append("  ").append(label).append('\n');
        res.report.append("  address: ").append(bt.address).append('\n');
        if (bt.name != null) res.report.append("  name: ").append(bt.name).append('\n');
        if (bt.deviceClass != null) res.report.append("  class: ").append(bt.deviceClass).append('\n');
        if (res.bt == null) res.bt = bt;
    }

    private static void describeHandover(Record r, Result res) {
        if (r.payload.length == 0) return;
        int v = r.payload[0] & 0xFF;
        res.report.append("  handover ").append(r.typeString().equals("Hs") ? "select" : "request")
                .append(", version ").append(v >> 4).append('.').append(v & 0x0F).append('\n');
        byte[] inner = new byte[r.payload.length - 1];
        System.arraycopy(r.payload, 1, inner, 0, inner.length);
        try {
            for (Record ac : parseRecords(inner)) {
                if (ac.tnf == 1 && "ac".equals(ac.typeString()) && ac.payload.length >= 2) {
                    int cps = ac.payload[0] & 0x03;
                    int refLen = ac.payload[1] & 0xFF;
                    String ref = refLen <= ac.payload.length - 2
                            ? new String(ac.payload, 2, refLen, StandardCharsets.US_ASCII) : "?";
                    res.report.append("  carrier -> record id \"").append(ref).append("\", power ")
                            .append(new String[]{"inactive", "active", "activating", "unknown"}[cps])
                            .append('\n');
                }
            }
        } catch (RuntimeException e) {
            res.report.append("  (could not read the carrier list)\n");
        }
    }

    // ------------------------------------------------------------------
    // Bluetooth out-of-band data

    /** application/vnd.bluetooth.ep.oob: 2-byte length, 6-byte address (reversed), then EIR blocks. */
    public static BtInfo parseEpOob(byte[] p) {
        if (p == null || p.length < 8) return null;
        BtInfo bt = new BtInfo();
        bt.address = addressReversed(p, 2);
        int oobLen = (p[0] & 0xFF) | ((p[1] & 0xFF) << 8);
        int end = (oobLen >= 8 && oobLen <= p.length) ? oobLen : p.length;
        parseEir(p, 8, end, bt);
        return bt;
    }

    /** application/vnd.bluetooth.le.oob: list of AD blocks. */
    public static BtInfo parseLeOob(byte[] p) {
        if (p == null) return null;
        BtInfo bt = new BtInfo();
        bt.lowEnergy = true;
        parseEir(p, 0, p.length, bt);
        return bt.address == null ? null : bt;
    }

    private static void parseEir(byte[] p, int start, int end, BtInfo bt) {
        int i = start;
        while (i < end) {
            int len = p[i] & 0xFF;
            if (len == 0) break;
            if (i + 1 + len > end) break;
            int t = p[i + 1] & 0xFF;
            int dataStart = i + 2;
            int dataLen = len - 1;
            if (t == 0x08 || t == 0x09) {
                String name = new String(p, dataStart, dataLen, StandardCharsets.UTF_8).trim();
                if (bt.name == null || t == 0x09) bt.name = name;
            } else if (t == 0x0D && dataLen == 3) {
                bt.deviceClass = String.format(Locale.ROOT, "%02X%02X%02X",
                        p[dataStart + 2], p[dataStart + 1], p[dataStart]);
            } else if (t == 0x1B && dataLen >= 6) {
                bt.address = addressReversed(p, dataStart);
            }
            i += 1 + len;
        }
    }

    private static String addressReversed(byte[] p, int off) {
        StringBuilder sb = new StringBuilder();
        for (int k = 5; k >= 0; k--) {
            sb.append(String.format(Locale.ROOT, "%02X", p[off + k] & 0xFF));
            if (k > 0) sb.append(':');
        }
        return sb.toString();
    }

    static String findMacText(byte[] data) {
        if (data == null) return null;
        String s = new String(data, StandardCharsets.ISO_8859_1);
        Matcher m = MAC_TEXT.matcher(s);
        if (m.find()) return m.group().replace('-', ':').toUpperCase(Locale.ROOT);
        return null;
    }

    // ------------------------------------------------------------------
    // Small helpers

    public static String tnfName(int tnf) {
        switch (tnf) {
            case 0: return "empty";
            case 1: return "well-known";
            case 2: return "MIME";
            case 3: return "absolute URI";
            case 4: return "external";
            case 5: return "unknown";
            case 6: return "unchanged";
            default: return "reserved";
        }
    }

    static String decodeText(byte[] p) {
        if (p.length == 0) return "";
        int status = p[0] & 0xFF;
        int langLen = status & 0x3F;
        boolean utf16 = (status & 0x80) != 0;
        if (1 + langLen > p.length) return printable(p);
        return new String(p, 1 + langLen, p.length - 1 - langLen,
                utf16 ? StandardCharsets.UTF_16 : StandardCharsets.UTF_8);
    }

    private static final String[] URI_PREFIX = {
            "", "http://www.", "https://www.", "http://", "https://", "tel:", "mailto:",
            "ftp://anonymous:anonymous@", "ftp://ftp.", "ftps://", "sftp://", "smb://", "nfs://",
            "ftp://", "dav://", "news:", "telnet://", "imap:", "rtsp://", "urn:", "pop:", "sip:",
            "sips:", "tftp:", "btspp://", "btl2cap://", "btgoep://", "tcpobex://", "irdaobex://",
            "file://", "urn:epc:id:", "urn:epc:tag:", "urn:epc:pat:", "urn:epc:raw:", "urn:epc:",
            "urn:nfc:"
    };

    static String decodeUri(byte[] p) {
        if (p.length == 0) return "";
        int code = p[0] & 0xFF;
        String prefix = code < URI_PREFIX.length ? URI_PREFIX[code] : "";
        return prefix + new String(p, 1, p.length - 1, StandardCharsets.UTF_8);
    }

    public static String hex(byte[] b) {
        if (b == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < b.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(String.format(Locale.ROOT, "%02X", b[i] & 0xFF));
        }
        return sb.toString();
    }

    static String printable(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            int c = x & 0xFF;
            sb.append(c >= 0x20 && c < 0x7F ? (char) c : '.');
        }
        return sb.toString();
    }

    public static boolean isValidAddress(String a) {
        return a != null && a.matches("([0-9A-F]{2}:){5}[0-9A-F]{2}");
    }
}
