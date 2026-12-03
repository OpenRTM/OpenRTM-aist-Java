package jp.go.aist.rtm.RTC.log;

import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.logging.ErrorManager;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

/** Sends log records in Fluent Forward Message mode over TCP. */
public final class FluentForwardHandler extends Handler {
    private final BlockingQueue<LogRecord> pending = new ArrayBlockingQueue<>(256);
    private final String host;
    private final int port;
    private final String tag;
    private final String managerName;
    private final Thread sender;
    private boolean closed;
    private Socket connection;

    /**
     * {@.ja
     * Fluent Forward の接続先とログに付けるタグを指定します。
     * }
     *
     * @param host Fluent Forward の送信先ホスト
     * @param port Fluent Forward の送信先 TCP ポート番号
     * @param tag ログ転送メッセージに付ける Fluent Forward タグ
     * @param managerName マネージャーの名前
     * @throws IllegalArgumentException ポート番号が 1 から 65535 の範囲外の場合
     */
    public FluentForwardHandler(String host, int port, String tag, String managerName) {
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Fluent Forward port is outside 1-65535");
        }
        this.host = host;
        this.port = port;
        this.tag = tag;
        this.managerName = managerName;
        sender = new Thread(this::sendLogs, "OpenRTM Fluent Forward");
        sender.setDaemon(true);
        sender.start();
    }

    /**
     * {@.ja
     * ログレコードを送信処理に渡します。
     * }
     *
     * @param record 送信待ちキューに追加するログレコード
     */
    @Override
    public synchronized void publish(LogRecord record) {
        if (!closed && isLoggable(record) && !pending.offer(record)) {
            reportError("Fluent Forward queue is full", null, ErrorManager.WRITE_FAILURE);
        }
    }

    /**
     * {@.ja
     * 保留中のログを順に送信します。
     * }
     */
    private void sendLogs() {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                LogRecord record = pending.take();
                try {
                    send(record);
                } catch (IOException e) {
                    synchronized (this) {
                        if (!closed) {
                            reportError("Could not send log to Fluent Forward", e,
                                        ErrorManager.WRITE_FAILURE);
                        }
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * {@.ja
     * ログ 1 件を MessagePack の Fluent Forward メッセージとして送信します。
     * }
     *
     * @param record 処理対象の記録
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private void send(LogRecord record) throws IOException {
        try (Socket socket = new Socket()) {
            synchronized (this) {
                if (closed) {
                    return;
                }
                connection = socket;
            }
            socket.connect(new InetSocketAddress(host, port), 1000);
            DataOutputStream output = new DataOutputStream(socket.getOutputStream());
            // MessagePack array [tag, Unix timestamp, record].
            output.writeByte(0x93);
            writeString(output, tag);
            output.writeByte(0xd3); // int64
            output.writeLong(Math.floorDiv(record.getMillis(), 1000));
            output.writeByte(0x84); // map of four fields
            writeField(output, "manager", managerName);
            writeField(output, "name", record.getLoggerName());
            writeField(output, "level", record.getLevel().getName());
            writeField(output, "message", record.getMessage());
            output.flush();
        } finally {
            synchronized (this) {
                connection = null;
            }
        }
    }

    /**
     * {@.ja
     * MessagePack マップに名前付き文字列フィールドを書き込みます。
     * }
     *
     * @param output データの出力先
     * @param key 設定またはデータを検索するキー
     * @param value 設定、転送または変換の対象となる値
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static void writeField(DataOutputStream output, String key, String value)
            throws IOException {
        writeString(output, key);
        writeString(output, value == null ? "" : value);
    }

    /**
     * {@.ja
     * UTF-8 の文字列に MessagePack の長さ情報を付けて出力します。
     * }
     *
     * @param output データの出力先
     * @param value 設定、転送または変換の対象となる値
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static void writeString(DataOutputStream output, String value) throws IOException {
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        output.writeByte(0xdb); // str32
        output.writeInt(encoded.length);
        output.write(encoded);
    }

    /**
     * {@.ja
     * 保留中のログの送信を試みます。
     * }
     */
    @Override
    public void flush() {
        // The sender flushes the socket after each log record.
    }

    /**
     * {@.ja
     * ログハンドラーの使用を終了します。
     * }
     */
    @Override
    public synchronized void close() {
        closed = true;
        sender.interrupt();
        pending.clear();
        if (connection != null) {
            try {
                connection.close();
            } catch (IOException e) {
                reportError("Could not close Fluent Forward connection", e,
                            ErrorManager.CLOSE_FAILURE);
            }
        }
    }
}
