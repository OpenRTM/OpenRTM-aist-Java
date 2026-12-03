package jp.go.aist.rtm.RTC.snmp;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/** The read-only SNMPv2c GET exchange used for host monitoring. */
final class SnmpV2Client {
    private static final int INTEGER = 0x02;
    private static final int OCTETS = 0x04;
    private static final int OID = 0x06;
    private static final int SEQUENCE = 0x30;
    private static final int GET = 0xa0;
    private static final int RESPONSE = 0xa2;
    private static final int TRAP = 0xa7;
    private static final int TIME_TICKS = 0x43;
    private static final String UPTIME_OID = "1.3.6.1.2.1.1.3.0";
    private static final String TRAP_OID = "1.3.6.1.6.3.1.1.4.1.0";
    private static final String COLD_START = "1.3.6.1.6.3.1.1.5.1";
    static final String EVENT_OID = "1.3.6.1.2.1.1.1.0";
    static final String NAME_OID = "1.3.6.1.2.1.1.5.0";
    private final byte[] community;
    private final int timeoutMillis;

    /**
     * {@.ja
     * 指定コミュニティとタイムアウトで SNMP クライアントを初期化します。
     * }
     *
     * @param community SNMP コミュニティ名
     * @param timeoutMillis 待機時間（ミリ秒）
     */
    SnmpV2Client(String community, int timeoutMillis) {
        this.community = community.getBytes(StandardCharsets.UTF_8);
        this.timeoutMillis = timeoutMillis;
    }

    /**
     * {@.ja
     * 指定した OID の値を SNMP GET で取得します。
     * }
     *
     * @param address 通信に使用するアドレス
     * @param oids 取得対象の SNMP オブジェクト識別子一覧
     * @return キーと対応する値のマッピング
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    Map<String, Object> get(InetSocketAddress address, List<String> oids) throws IOException {
        int requestId = ThreadLocalRandom.current().nextInt(1, Integer.MAX_VALUE);
        byte[] query = request(community, requestId, oids);
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.connect(address);
            socket.setSoTimeout(timeoutMillis);
            socket.send(new DatagramPacket(query, query.length));
            byte[] buffer = new byte[65507];
            DatagramPacket reply = new DatagramPacket(buffer, buffer.length);
            socket.receive(reply);
            return response(Arrays.copyOf(buffer, reply.getLength()), community, requestId, oids);
        }
    }

    /**
     * {@.ja
     * マネージャの登録応答パケットをエンコードします。
     * }
     *
     * @param managerName マネージャーの名前
     * @param uptimeTicks 機器の稼働時間を示す SNMP TimeTicks 値
     * @return 取得または符号化したバイト列
     */
    byte[] registrationReply(String managerName, long uptimeTicks) {
        int requestId = ThreadLocalRandom.current().nextInt(1, Integer.MAX_VALUE);
        return tlv(SEQUENCE, integer(1), tlv(OCTETS, community),
                tlv(TRAP, integer(requestId), integer(0), integer(0),
                        tlv(SEQUENCE,
                                binding(UPTIME_OID, tlv(TIME_TICKS, BigInteger.valueOf(uptimeTicks).toByteArray())),
                                binding(TRAP_OID, tlv(OID, oidBytes(COLD_START))),
                                binding(EVENT_OID, tlv(OCTETS, "Register Device Reply".getBytes(StandardCharsets.UTF_8))),
                                binding(NAME_OID, tlv(OCTETS, managerName.getBytes(StandardCharsets.UTF_8))))));
    }

    /**
     * {@.ja
     * SNMP 通知パケットからトラップの内容を読み取ります。
     * }
     *
     * @param bytes 処理対象のバイト列
     * @return 生成または取得した TrapPayload オブジェクト
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    TrapPayload decodeTrap(byte[] bytes) throws IOException {
        Reader pdu = readPdu(bytes, community, TRAP);
        pdu.integer(); // request ID
        if (pdu.integer() != 0 || pdu.integer() != 0) {
            throw new IOException("Invalid SNMP trap status");
        }
        Reader bindings = pdu.read(SEQUENCE);
        pdu.end();
        Reader uptime = bindings.read(SEQUENCE);
        requireOid(uptime, UPTIME_OID);
        byte[] ticks = uptime.read(TIME_TICKS).bytes();
        uptime.end();
        if (ticks.length == 0 || ticks.length > 5 || ticks[0] < 0
                || new BigInteger(ticks).bitLength() > 32) {
            throw new IOException("Invalid SNMP trap uptime");
        }
        Reader type = bindings.read(SEQUENCE);
        requireOid(type, TRAP_OID);
        String notification = oidString(type.read(OID).bytes());
        type.end();

        String message = null;
        String device = null;
        while (bindings.hasRemaining()) {
            Reader entry = bindings.read(SEQUENCE);
            byte[] key = entry.read(OID).bytes();
            int tag = entry.peek();
            byte[] value = entry.read(tag).bytes();
            entry.end();
            if (tag == OCTETS && Arrays.equals(key, oidBytes(EVENT_OID))) {
                message = new String(value, StandardCharsets.UTF_8);
            } else if (tag == OCTETS && Arrays.equals(key, oidBytes(NAME_OID))) {
                device = new String(value, StandardCharsets.UTF_8);
            }
        }
        return new TrapPayload(notification, message, device);
    }

    /**
     * {@.ja
     * SNMP 通知から読み取った OID、メッセージ、デバイス情報を保持します。
     * }
     */
    static final class TrapPayload {
        final String notificationOid;
        final String message;
        final String device;

        /**
         * {@.ja
         * 通知から得た各値を保持します。
         * }
         *
         * @param notificationOid 通知の種別を示す OID
         * @param message 通知またはエラーのメッセージ
         * @param device 通知に含まれるデバイス情報
         */
        TrapPayload(String notificationOid, String message, String device) {
            this.notificationOid = notificationOid;
            this.message = message;
            this.device = device;
        }
    }

    /**
     * {@.ja
     * OID と値を持つ変数バインディングをエンコードします。
     * }
     *
     * @param oid 対象の SNMP オブジェクト識別子
     * @param value 設定、転送または変換の対象となる値
     * @return 取得または符号化したバイト列
     */
    private static byte[] binding(String oid, byte[] value) {
        return tlv(SEQUENCE, tlv(OID, oidBytes(oid)), value);
    }

    /**
     * {@.ja
     * BER 形式の OID をドット区切りの文字列に変換します。
     * }
     *
     * @param bytes 処理対象のバイト列
     * @return 生成または取得した文字列
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static String oidString(byte[] bytes) throws IOException {
        StringBuilder result = new StringBuilder();
        long arc = 0;
        boolean partial = false;
        for (byte element : bytes) {
            int octet = element & 0xff;
            if (arc > (0x10000004fL >>> 7)) {
                throw new IOException("SNMP OID arc is too large");
            }
            arc = (arc << 7) | (octet & 0x7f);
            partial = (octet & 0x80) != 0;
            if (!partial) {
                if (result.length() == 0) {
                    long first = Math.min(2, arc / 40);
                    long second = arc - 40 * first;
                    if (second > 0xffffffffL) {
                        throw new IOException("SNMP OID arc is too large");
                    }
                    result.append(first).append('.').append(second);
                } else {
                    if (arc > 0xffffffffL) {
                        throw new IOException("SNMP OID arc is too large");
                    }
                    result.append('.').append(arc);
                }
                arc = 0;
            }
        }
        if (result.length() == 0 || partial) {
            throw new IOException("Invalid SNMP OID");
        }
        return result.toString();
    }

    /**
     * {@.ja
     * SNMP GET リクエストをエンコードします。
     * }
     *
     * @param community SNMP コミュニティ名
     * @param id 照合または識別に使う ID
     * @param oids 取得対象の SNMP オブジェクト識別子一覧
     * @return 取得または符号化したバイト列
     */
    private static byte[] request(byte[] community, int id, List<String> oids) {
        ByteArrayOutputStream bindings = new ByteArrayOutputStream();
        for (String oid : oids) {
            byte[] entry = binding(oid, tlv(0x05));
            bindings.write(entry, 0, entry.length);
        }
        return tlv(SEQUENCE, integer(1), tlv(OCTETS, community),
                tlv(GET, integer(id), integer(0), integer(0), tlv(SEQUENCE, bindings.toByteArray())));
    }

    /**
     * {@.ja
     * 応答パケットを検証して要求した OID の値を取得します。
     * }
     *
     * @param data 処理対象のデータ
     * @param community SNMP コミュニティ名
     * @param id 照合または識別に使う ID
     * @param oids 取得対象の SNMP オブジェクト識別子一覧
     * @return キーと対応する値のマッピング
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static Map<String, Object> response(byte[] data, byte[] community, int id, List<String> oids)
            throws IOException {
        Reader pdu = readPdu(data, community, RESPONSE);
        if (pdu.integer() != id) {
            throw new IOException("SNMP response request ID does not match");
        }
        int error = pdu.integer();
        pdu.integer(); // error-index
        if (error != 0) {
            throw new IOException("SNMP agent returned error status " + error);
        }

        Reader bindings = pdu.read(SEQUENCE);
        pdu.end();
        Map<String, Object> values = new LinkedHashMap<>();
        for (String oid : oids) {
            Reader entry = bindings.read(SEQUENCE);
            requireOid(entry, oid);
            int tag = entry.peek();
            byte[] value = entry.read(tag).bytes();
            entry.end();
            if (tag == OCTETS) {
                values.put(oid, new String(value, StandardCharsets.UTF_8));
            } else if (tag == INTEGER || tag == 0x41 || tag == 0x42 || tag == 0x43 || tag == 0x46) {
                if (value.length == 0 || value.length > 9) {
                    throw new IOException("Invalid SNMP numeric value");
                }
                values.put(oid, tag == INTEGER ? new BigInteger(value) : new BigInteger(1, value));
            }
        }
        bindings.end();
        return values;
    }

    /**
     * {@.ja
     * SNMP メッセージを検証して指定種別の PDU を取り出します。
     * }
     *
     * @param data 処理対象のデータ
     * @param community SNMP コミュニティ名
     * @param tag BER 要素のタグ
     * @return 生成または取得した Reader オブジェクト
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static Reader readPdu(byte[] data, byte[] community, int tag) throws IOException {
        Reader packet = new Reader(data);
        Reader envelope = packet.read(SEQUENCE);
        packet.end();
        if (envelope.integer() != 1 || !Arrays.equals(envelope.read(OCTETS).bytes(), community)) {
            throw new IOException("Unexpected SNMP version or community");
        }
        Reader pdu = envelope.read(tag);
        envelope.end();
        return pdu;
    }

    /**
     * {@.ja
     * 変数バインディング内の OID が期待値と一致することを確認します。
     * }
     *
     * @param parent 子要素の取得元となる親要素
     * @param oid 対象の SNMP オブジェクト識別子
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static void requireOid(Reader parent, String oid) throws IOException {
        if (!Arrays.equals(parent.read(OID).bytes(), oidBytes(oid))) {
            throw new IOException("Unexpected SNMP OID");
        }
    }

    /**
     * {@.ja
     * ドット区切りの OID を BER 形式へ変換します。
     * }
     *
     * @param oid 対象の SNMP オブジェクト識別子
     * @return 取得または符号化したバイト列
     */
    private static byte[] oidBytes(String oid) {
        String[] arcs = oid.split("\\.");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        appendArc(bytes, 40L * Long.parseLong(arcs[0]) + Long.parseLong(arcs[1]));
        for (int i = 2; i < arcs.length; ++i) {
            appendArc(bytes, Long.parseLong(arcs[i]));
        }
        return bytes.toByteArray();
    }

    /**
     * {@.ja
     * OID の構成要素を可変長形式で出力に追加します。
     * }
     *
     * @param bytes 処理対象のバイト列
     * @param arc OID を構成する整数
     */
    private static void appendArc(ByteArrayOutputStream bytes, long arc) {
        int shift = 0;
        while ((arc >>> shift) >= 128) {
            shift += 7;
        }
        while (shift > 0) {
            bytes.write((int) ((arc >>> shift) & 0x7f) | 0x80);
            shift -= 7;
        }
        bytes.write((int) (arc & 0x7f));
    }

    /**
     * {@.ja
     * 整数を BER 形式の INTEGER 要素に変換します。
     * }
     *
     * @param value 設定、転送または変換の対象となる値
     * @return 取得または符号化したバイト列
     */
    private static byte[] integer(int value) {
        return tlv(INTEGER, BigInteger.valueOf(value).toByteArray());
    }

    /**
     * {@.ja
     * タグ、長さ、および値を持つ BER 要素を生成します。
     * }
     *
     * @param tag BER 要素のタグ
     * @param values 設定、転送または変換の対象となる値の一覧
     * @return 取得または符号化したバイト列
     */
    private static byte[] tlv(int tag, byte[]... values) {
        int size = 0;
        for (byte[] value : values) {
            size += value.length;
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.write(tag);
        if (size < 128) {
            bytes.write(size);
        } else {
            int width = (Integer.SIZE - Integer.numberOfLeadingZeros(size) + 7) / 8;
            bytes.write(0x80 | width);
            for (int i = width - 1; i >= 0; --i) {
                bytes.write(size >>> (8 * i));
            }
        }
        for (byte[] value : values) {
            bytes.write(value, 0, value.length);
        }
        return bytes.toByteArray();
    }

    /**
     * {@.ja
     * 指定範囲内の BER 要素を順番に読み取ります。
     * }
     */
    private static final class Reader {
        private final byte[] data;
        private final int limit;
        private int position;

        /**
         * {@.ja
         * 指定したバイト列を読み取るリーダーを生成します。
         * }
         *
         * @param data 処理対象のデータ
         */
        Reader(byte[] data) {
            this(data, 0, data.length);
        }

        /**
         * {@.ja
         * 指定したバイト列を読み取るリーダーを生成します。
         * }
         *
         * @param data 処理対象のデータ
         * @param position 読み取り開始位置
         * @param limit 処理対象の上限または読み取り範囲の末尾
         */
        private Reader(byte[] data, int position, int limit) {
            this.data = data;
            this.position = position;
            this.limit = limit;
        }

        /**
         * {@.ja
         * 読み取り範囲内に未処理のデータがあるかを確認します。
         * }
         *
         * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
         */
        boolean hasRemaining() {
            return position < limit;
        }

        /**
         * {@.ja
         * 読み取り位置を進めずに次のオクテットを取得します。
         * }
         *
         * @return 取得または計算した値
         * @throws IOException 通信または入出力の処理に失敗した場合
         */
        int peek() throws IOException {
            if (position == limit) {
                throw new IOException("Truncated SNMP response");
            }
            return data[position] & 0xff;
        }

        /**
         * {@.ja
         * 次のオクテットを読み取って位置を進めます。
         * }
         *
         * @return 取得または計算した値
         * @throws IOException 通信または入出力の処理に失敗した場合
         */
        private int octet() throws IOException {
            int value = peek();
            ++position;
            return value;
        }

        /**
         * {@.ja
         * 指定タグの BER 要素を読み取り値部分のリーダーを返します。
         * }
         *
         * @param tag BER 要素のタグ
         * @return 生成または取得した Reader オブジェクト
         * @throws IOException 通信または入出力の処理に失敗した場合
         */
        Reader read(int tag) throws IOException {
            if (octet() != tag) {
                throw new IOException("Unexpected SNMP response field");
            }
            int length = octet();
            if ((length & 0x80) != 0) {
                int width = length & 0x7f;
                if (width == 0 || width > 3) {
                    throw new IOException("Unsupported SNMP field length");
                }
                length = 0;
                for (int i = 0; i < width; ++i) {
                    length = (length << 8) | octet();
                }
            }
            if (length > limit - position) {
                throw new IOException("Truncated SNMP response field");
            }
            Reader value = new Reader(data, position, position + length);
            position += length;
            return value;
        }

        /**
         * {@.ja
         * BER の整数値を読み取ります。
         * }
         *
         * @return 取得または計算した値
         * @throws IOException 通信または入出力の処理に失敗した場合
         */
        int integer() throws IOException {
            byte[] bytes = read(INTEGER).bytes();
            if (bytes.length == 0 || bytes.length > 4) {
                throw new IOException("Invalid SNMP integer");
            }
            return new BigInteger(bytes).intValue();
        }

        /**
         * {@.ja
         * 範囲内の残りのバイト列を取得します。
         * }
         *
         * @return 取得または符号化したバイト列
         */
        byte[] bytes() {
            return Arrays.copyOfRange(data, position, limit);
        }

        /**
         * {@.ja
         * 範囲内のデータをすべて読み取ったことを確認します。
         * }
         *
         * @throws IOException 通信または入出力の処理に失敗した場合
         */
        void end() throws IOException {
            if (position != limit) {
                throw new IOException("Unexpected trailing SNMP data");
            }
        }
    }
}
