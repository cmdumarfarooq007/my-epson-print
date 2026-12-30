package me.print.net;

import java.io.ByteArrayOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import me.print.model.PrinterInfo;

/**
 * Lightweight zero-dependency SNMPv1/v2c GET client (UDP port 161) used as a
 * fallback for ink/toner levels when IPP marker-levels are empty or missing.
 * Queries RFC 3805 Printer-MIB prtMarkerSuppliesTable (1.3.6.1.2.1.43.11.1.1).
 */
public final class SnmpClient {
    private static final int SNMP_PORT = 161;
    private static final int TIMEOUT_MS = 900;
    private static final String COMMUNITY = "public";
    private static final int MAX_SUPPLIES = 8;

    // 1.3.6.1.2.1.43.11.1.1.<col>.1.<idx>
    private static final int[] OID_TYPE = {1, 3, 6, 1, 2, 1, 43, 11, 1, 1, 5, 1};
    private static final int[] OID_DESC = {1, 3, 6, 1, 2, 1, 43, 11, 1, 1, 6, 1};
    private static final int[] OID_MAX = {1, 3, 6, 1, 2, 1, 43, 11, 1, 1, 8, 1};
    private static final int[] OID_LEVEL = {1, 3, 6, 1, 2, 1, 43, 11, 1, 1, 9, 1};

    private SnmpClient() {}

    /**
     * Fetches ink levels via SNMPv2c GET; falls back gracefully to empty list on any error.
     */
    public static List<PrinterInfo.InkLevel> fetchInkLevels(String host) {
        List<PrinterInfo.InkLevel> levels = new ArrayList<>();
        if (host == null || host.trim().isEmpty()) return levels;
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(TIMEOUT_MS);
            InetAddress addr = InetAddress.getByName(host.trim());
            for (int i = 1; i <= MAX_SUPPLIES; i++) {
                Object descVal = getSingle(socket, addr, append(OID_DESC, i), 100 + i);
                if (descVal == null) continue;
                String name = descVal.toString().trim();
                if (name.isEmpty()) continue;

                Object maxVal = getSingle(socket, addr, append(OID_MAX, i), 200 + i);
                Object lvlVal = getSingle(socket, addr, append(OID_LEVEL, i), 300 + i);
                Object typeVal = getSingle(socket, addr, append(OID_TYPE, i), 400 + i);
                int max = (maxVal instanceof Integer) ? (Integer) maxVal : 100;
                int cur = (lvlVal instanceof Integer) ? (Integer) lvlVal : -1;
                int typeCode = (typeVal instanceof Integer) ? (Integer) typeVal : 0;
                // RFC 3805 PrtMarkerSuppliesTypeTC: 4 = wasteToner, 5 = wasteInk, 18 = wasteWax
                String mType = (typeCode == 4 || typeCode == 5 || typeCode == 18) ? "waste-ink" : "";
                int pct;
                if (cur < 0) {
                    pct = cur;
                } else if (max > 0) {
                    pct = Math.max(0, Math.min(100, (int) Math.round((cur * 100.0) / max)));
                } else {
                    pct = Math.max(0, Math.min(100, cur));
                }
                levels.add(new PrinterInfo.InkLevel(name, pct, guessColor(name), mType));
            }
        } catch (Exception ignored) {}
        return levels;
    }

    private static Object getSingle(DatagramSocket socket, InetAddress addr, int[] oid, int reqId) {
        try {
            byte[] packet = buildGetRequest(COMMUNITY, oid, reqId);
            DatagramPacket out = new DatagramPacket(packet, packet.length, addr, SNMP_PORT);
            socket.send(out);
            byte[] buf = new byte[1024];
            long deadline = System.currentTimeMillis() + TIMEOUT_MS;
            for (int tries = 0; tries < 4; tries++) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) return null;
                socket.setSoTimeout((int) remaining);
                DatagramPacket in = new DatagramPacket(buf, buf.length);
                socket.receive(in);
                Integer respId = parseRequestId(buf, in.getLength());
                if (respId == null || respId != reqId) continue;
                return parseFirstVarbindValue(buf, in.getLength());
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    public static Integer parseRequestId(byte[] data, int length) {
        int[] pos = {0};
        if (!expectTag(data, length, pos, 0x30)) return null;
        if (readLength(data, length, pos) < 0) return null;
        skipTlv(data, length, pos); // version
        skipTlv(data, length, pos); // community
        if (pos[0] >= length) return null;
        int pduTag = data[pos[0]++] & 0xFF;
        if (pduTag != 0xA2) return null;
        if (readLength(data, length, pos) < 0) return null;
        Object idObj = readIntTlv(data, length, pos);
        return (idObj instanceof Integer) ? (Integer) idObj : null;
    }

    public static byte[] buildGetRequest(String community, int[] oid, int requestId) {
        byte[] encodedOid = encodeOid(oid);
        byte[] varbind = tlv(0x30, concat(tlv(0x06, encodedOid), new byte[]{0x05, 0x00}));
        byte[] varbindList = tlv(0x30, varbind);
        byte[] pduBody = concat(
                tlv(0x02, encodeInt(requestId)),
                tlv(0x02, new byte[]{0x00}), // error-status
                tlv(0x02, new byte[]{0x00}), // error-index
                varbindList
        );
        byte[] pdu = tlv(0xA0, pduBody); // GetRequest-PDU
        byte[] msgBody = concat(
                tlv(0x02, new byte[]{0x01}), // version = SNMPv2c (1)
                tlv(0x04, community.getBytes(StandardCharsets.US_ASCII)),
                pdu
        );
        return tlv(0x30, msgBody);
    }

    public static Object parseFirstVarbindValue(byte[] data, int length) {
        int[] pos = {0};
        if (!expectTag(data, length, pos, 0x30)) return null; // Message
        if (readLength(data, length, pos) < 0) return null;
        skipTlv(data, length, pos); // version
        skipTlv(data, length, pos); // community
        if (pos[0] >= length) return null;
        int pduTag = data[pos[0]++] & 0xFF;
        if (pduTag != 0xA2) return null; // GetResponse-PDU
        if (readLength(data, length, pos) < 0) return null;
        skipTlv(data, length, pos); // request-id
        Object errObj = readIntTlv(data, length, pos); // error-status
        if (!(errObj instanceof Integer) || (Integer) errObj != 0) return null;
        skipTlv(data, length, pos); // error-index
        if (!expectTag(data, length, pos, 0x30)) return null; // VarBindList
        if (readLength(data, length, pos) < 0) return null;
        if (!expectTag(data, length, pos, 0x30)) return null; // VarBind
        if (readLength(data, length, pos) < 0) return null;
        skipTlv(data, length, pos); // OID
        if (pos[0] >= length) return null;
        int valTag = data[pos[0]++] & 0xFF;
        int valLen = readLength(data, length, pos);
        if (valLen < 0 || pos[0] + valLen > length) return null;
        if (valTag == 0x04) {
            return new String(data, pos[0], valLen, StandardCharsets.UTF_8);
        } else if (valTag == 0x02) {
            return decodeInt(data, pos[0], valLen);
        }
        return null;
    }

    public static byte[] encodeOid(int[] oid) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (oid.length < 2) return out.toByteArray();
        out.write(oid[0] * 40 + oid[1]);
        for (int i = 2; i < oid.length; i++) {
            writeBase128(out, oid[i]);
        }
        return out.toByteArray();
    }

    private static void writeBase128(ByteArrayOutputStream out, int val) {
        if (val < 128) {
            out.write(val);
            return;
        }
        byte[] tmp = new byte[5];
        int idx = 0;
        tmp[idx++] = (byte) (val & 0x7F);
        val >>>= 7;
        while (val > 0) {
            tmp[idx++] = (byte) ((val & 0x7F) | 0x80);
            val >>>= 7;
        }
        for (int i = idx - 1; i >= 0; i--) out.write(tmp[i]);
    }

    private static byte[] encodeInt(int value) {
        if (value == 0) return new byte[]{0};
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int shift = 24;
        while (shift > 0 && ((value >> shift) == 0 || (value >> shift) == -1)) {
            int nextByte = (value >> (shift - 8)) & 0xFF;
            if ((value >= 0 && (nextByte & 0x80) == 0) || (value < 0 && (nextByte & 0x80) != 0)) {
                shift -= 8;
            } else {
                break;
            }
        }
        for (int s = shift; s >= 0; s -= 8) out.write((value >> s) & 0xFF);
        return out.toByteArray();
    }

    private static int decodeInt(byte[] data, int start, int len) {
        if (len <= 0) return 0;
        int val = (data[start] < 0) ? -1 : 0;
        for (int i = 0; i < len; i++) {
            val = (val << 8) | (data[start + i] & 0xFF);
        }
        return val;
    }

    private static byte[] tlv(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int len = content.length;
        if (len < 128) {
            out.write(len);
        } else if (len < 256) {
            out.write(0x81);
            out.write(len);
        } else {
            out.write(0x82);
            out.write((len >> 8) & 0xFF);
            out.write(len & 0xFF);
        }
        out.write(content, 0, content.length);
        return out.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.write(p, 0, p.length);
        return out.toByteArray();
    }

    private static int[] append(int[] base, int last) {
        int[] out = new int[base.length + 1];
        System.arraycopy(base, 0, out, 0, base.length);
        out[base.length] = last;
        return out;
    }

    private static boolean expectTag(byte[] data, int length, int[] pos, int tag) {
        if (pos[0] >= length) return false;
        return (data[pos[0]++] & 0xFF) == tag;
    }

    private static int readLength(byte[] data, int length, int[] pos) {
        if (pos[0] >= length) return -1;
        int b = data[pos[0]++] & 0xFF;
        if ((b & 0x80) == 0) return b;
        int numBytes = b & 0x7F;
        if (numBytes <= 0 || numBytes > 4 || pos[0] + numBytes > length) return -1;
        int len = 0;
        for (int i = 0; i < numBytes; i++) {
            len = (len << 8) | (data[pos[0]++] & 0xFF);
        }
        return len;
    }

    private static void skipTlv(byte[] data, int length, int[] pos) {
        if (pos[0] >= length) return;
        pos[0]++;
        int len = readLength(data, length, pos);
        if (len >= 0 && pos[0] + len <= length) pos[0] += len;
    }

    private static Object readIntTlv(byte[] data, int length, int[] pos) {
        if (!expectTag(data, length, pos, 0x02)) return null;
        int len = readLength(data, length, pos);
        if (len < 0 || pos[0] + len > length) return null;
        int v = decodeInt(data, pos[0], len);
        pos[0] += len;
        return v;
    }

    private static String guessColor(String name) {
        String l = name.toLowerCase();
        if (l.contains("cyan")) return "#00AEEF";
        if (l.contains("magenta")) return "#EC008C";
        if (l.contains("yellow")) return "#FFD400";
        if (l.contains("black") || l.contains("bk")) return "#222222";
        if (l.contains("maintenance") || l.contains("waste")) return "#B59E49";
        return "#666666";
    }
}
