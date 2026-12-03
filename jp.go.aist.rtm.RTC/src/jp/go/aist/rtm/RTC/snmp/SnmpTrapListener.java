package jp.go.aist.rtm.RTC.snmp;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/** Receives SNMPv2c traps on a configurable local UDP interface. */
final class SnmpTrapListener implements AutoCloseable {
    private final DatagramSocket socket;
    private final SnmpV2Client client;
    private final String managerName;
    private final int replyPort;
    private final long started = System.nanoTime();
    private final Predicate<SNMPManager.Trap> onTrap;

    /**
     * {@.ja
     * 指定アドレスで SNMP トラップの受信を開始します。
     * }
     *
     * @param address 通信に使用するアドレス
     * @param client SNMP クライアント
     * @param managerName マネージャーの名前
     * @param onTrap トラップ受信時に呼び出すコールバック
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    SnmpTrapListener(InetSocketAddress address, SnmpV2Client client, String managerName,
                     Predicate<SNMPManager.Trap> onTrap) throws IOException {
        this.client = client;
        this.managerName = managerName;
        this.onTrap = onTrap;
        socket = new DatagramSocket(address);
        replyPort = socket.getLocalPort();
        try {
            Thread worker = new Thread(this::receive, "OpenRTM SNMP traps");
            worker.setDaemon(true);
            worker.start();
        } catch (RuntimeException | Error failure) {
            socket.close();
            throw failure;
        }
    }

    /**
     * {@.ja
     * 受信したデータグラムを読み取り通知を処理します。
     * }
     */
    private void receive() {
        byte[] buffer = new byte[65507];
        while (!socket.isClosed()) {
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            try {
                socket.receive(packet);
            } catch (IOException e) {
                if (!socket.isClosed()) {
                    System.err.println("SNMP trap listener: " + e.getMessage());
                    socket.close();
                }
                return;
            }
            SnmpV2Client.TrapPayload payload;
            try {
                payload = client.decodeTrap(Arrays.copyOf(buffer, packet.getLength()));
            } catch (IOException e) {
                // Malformed packets and packets for other communities have no effect.
                continue;
            }
            InetAddress sender = packet.getAddress();
            SNMPManager.Trap trap = new SNMPManager.Trap(sender.getHostAddress(), payload);
            if (onTrap.test(trap)) {
                sendReply(sender);
            }
        }
    }

    /**
     * {@.ja
     * 登録通知の応答を送信元へ送信します。
     * }
     *
     * @param peer 通信相手のアドレスまたはエンドポイント
     */
    private void sendReply(InetAddress peer) {
        long ticks = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) / 10;
        byte[] data = client.registrationReply(managerName, ticks & 0xffffffffL);
        try {
            socket.send(new DatagramPacket(data, data.length, peer, replyPort));
        } catch (IOException e) {
            if (!socket.isClosed()) {
                System.err.println("SNMP trap reply: " + e.getMessage());
            }
        }
    }

    /**
     * {@.ja
     * 受信用ソケットを閉じてトラップの受信を終了します。
     * }
     */
    @Override
    public void close() {
        socket.close();
    }
}
