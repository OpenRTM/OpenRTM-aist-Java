import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import DDS.*;
import OpenDDS.DCPS.*;
import RTC.TimedLong;
import RTC.TimedLongDataReader;
import RTC.TimedLongDataReaderHelper;
import RTC.TimedLongDataWriter;
import RTC.TimedLongDataWriterHelper;
import RTC.TimedLongHolder;
import RTC.TimedLongTypeSupportImpl;
import org.omg.CORBA.StringSeqHolder;

/** Optional OpenDDS subprocess for the OpenRTM topic port transport. */
public final class OpenRtmDdsEndpoint {
    /**
     * {@.ja
     * インスタンス化を禁止します。
     * }
     */
    private OpenRtmDdsEndpoint() { }

    /**
     * {@.ja
     * コマンドラインの設定に従い DDS の送信または受信を開始します。
     * }
     *
     * @param args コマンドライン引数
     * @throws Exception 処理中にエラーが発生した場合
     */
    public static void main(String[] args) throws Exception {
        if (args.length != 7 || !("publish".equals(args[1]) || "subscribe".equals(args[1]))) {
            throw new IllegalArgumentException("Expected config direction topic depth domain reliability durability");
        }
        int depth = Integer.parseInt(args[3]);
        int domain = Integer.parseInt(args[4]);
        ReliabilityQosPolicyKind reliability = "reliable".equals(args[5])
                ? ReliabilityQosPolicyKind.RELIABLE_RELIABILITY_QOS
                : ReliabilityQosPolicyKind.BEST_EFFORT_RELIABILITY_QOS;
        DurabilityQosPolicyKind durability = "transient_local".equals(args[6])
                ? DurabilityQosPolicyKind.TRANSIENT_LOCAL_DURABILITY_QOS
                : DurabilityQosPolicyKind.VOLATILE_DURABILITY_QOS;
        DomainParticipantFactory factory = required(TheParticipantFactory.WithArgs(
                new StringSeqHolder(new String[]{"-DCPSConfigFile", args[0]})), "DDS factory");
        DomainParticipant participant = null;
        try {
            participant = required(factory.create_participant(domain, PARTICIPANT_QOS_DEFAULT.get(),
                    null, DEFAULT_STATUS_MASK.value), "DDS participant");
            TimedLongTypeSupportImpl type = new TimedLongTypeSupportImpl();
            check(type.register_type(participant, ""), "register RTC::TimedLong");
            Topic topic = required(participant.create_topic(args[2], type.get_type_name(),
                    TOPIC_QOS_DEFAULT.get(), null, DEFAULT_STATUS_MASK.value), "DDS topic");
            if ("publish".equals(args[1])) {
                publish(participant, topic, depth, reliability, durability);
            } else {
                subscribe(participant, topic, depth, reliability, durability);
            }
        } finally {
            if (participant != null) {
                participant.delete_contained_entities();
                factory.delete_participant(participant);
            }
            TheServiceParticipant.shutdown();
        }
    }

    /**
     * {@.ja
     * 標準入力から読み取ったデータを DDS トピックに送信します。
     * }
     *
     * @param participant DDS ドメイン参加者
     * @param topic 通信対象のトピック名
     * @param depth 履歴またはキューに保持する件数
     * @param reliability DDS の信頼性 QoS
     * @param durability DDS の耐久性 QoS
     * @throws Exception 処理中にエラーが発生した場合
     */
    private static void publish(DomainParticipant participant, Topic topic, int depth,
                                ReliabilityQosPolicyKind reliability, DurabilityQosPolicyKind durability)
            throws Exception {
        Publisher publisher = required(participant.create_publisher(PUBLISHER_QOS_DEFAULT.get(),
                null, DEFAULT_STATUS_MASK.value), "DDS publisher");
        DataWriterQosHolder qos = new DataWriterQosHolder(DATAWRITER_QOS_DEFAULT.get());
        check(publisher.get_default_datawriter_qos(qos), "get writer QoS");
        configure(qos.value.reliability, qos.value.durability, qos.value.history, depth, reliability, durability);
        TimedLongDataWriter writer = required(TimedLongDataWriterHelper.narrow(publisher.create_datawriter(
                topic, qos.value, null, DEFAULT_STATUS_MASK.value)), "DDS writer");
        ready();
        try (BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.US_ASCII))) {
            String line;
            while ((line = input.readLine()) != null) {
                String[] fields = line.split("\\t", -1);
                if (fields.length != 3) {
                    throw new IllegalArgumentException("Invalid TimedLong frame");
                }
                int nanos = Integer.parseInt(fields[1]);
                if (nanos < 0 || nanos >= 1_000_000_000) {
                    throw new IllegalArgumentException("Invalid TimedLong timestamp");
                }
                TimedLong sample = new TimedLong(new RTC.Time(Integer.parseUnsignedInt(fields[0]), nanos),
                        Integer.parseInt(fields[2]));
                check(writer.write(sample, HANDLE_NIL.value), "write TimedLong");
            }
        }
    }

    /**
     * {@.ja
     * DDS トピックから受信したデータを標準出力に書き出します。
     * }
     *
     * @param participant DDS ドメイン参加者
     * @param topic 通信対象のトピック名
     * @param depth 履歴またはキューに保持する件数
     * @param reliability DDS の信頼性 QoS
     * @param durability DDS の耐久性 QoS
     * @throws InterruptedException 待機中にスレッドが割り込まれた場合
     */
    private static void subscribe(DomainParticipant participant, Topic topic, int depth,
                                  ReliabilityQosPolicyKind reliability, DurabilityQosPolicyKind durability)
            throws InterruptedException {
        Subscriber subscriber = required(participant.create_subscriber(SUBSCRIBER_QOS_DEFAULT.get(),
                null, DEFAULT_STATUS_MASK.value), "DDS subscriber");
        DataReaderQosHolder qos = new DataReaderQosHolder(DATAREADER_QOS_DEFAULT.get());
        check(subscriber.get_default_datareader_qos(qos), "get reader QoS");
        configure(qos.value.reliability, qos.value.durability, qos.value.history, depth, reliability, durability);
        TimedLongDataReader reader = required(TimedLongDataReaderHelper.narrow(subscriber.create_datareader(
                topic, qos.value, null, DEFAULT_STATUS_MASK.value)), "DDS reader");
        ready();
        TimedLongHolder sample = new TimedLongHolder();
        SampleInfoHolder info = new SampleInfoHolder();
        while (!Thread.currentThread().isInterrupted()) {
            int status = reader.take_next_sample(sample, info);
            if (status == RETCODE_NO_DATA.value) {
                Thread.sleep(10);
            } else {
                check(status, "read TimedLong");
                if (info.value.valid_data) {
                    TimedLong value = sample.value;
                    System.out.println(Integer.toUnsignedString(value.tm.sec) + "\t" + value.tm.nsec
                            + "\t" + value.data);
                    if (System.out.checkError()) {
                        break;
                    }
                }
            }
        }
    }

    /**
     * {@.ja
     * 履歴、信頼性および耐久性の QoS を設定します。
     * }
     *
     * @param reliability DDS の信頼性 QoS
     * @param durability DDS の耐久性 QoS
     * @param history DDS の履歴 QoS
     * @param depth 履歴またはキューに保持する件数
     * @param kind 設定する種別
     * @param lifetime DDS の寿命 QoS
     */
    private static void configure(ReliabilityQosPolicy reliability, DurabilityQosPolicy durability,
                                  HistoryQosPolicy history, int depth, ReliabilityQosPolicyKind kind,
                                  DurabilityQosPolicyKind lifetime) {
        reliability.kind = kind;
        durability.kind = lifetime;
        history.kind = HistoryQosPolicyKind.KEEP_LAST_HISTORY_QOS;
        history.depth = depth;
    }

    /**
     * {@.ja
     * 初期化の完了を呼び出し元へ通知します。
     * }
     */
    private static void ready() {
        System.out.println("READY");
        System.out.flush();
    }

    /**
     * {@.ja
     * 必須の DDS オブジェクトが生成されたことを確認します。
     * }
     *
     * @param <T> 必須オブジェクトの型
     * @param value 設定、転送または変換の対象となる値
     * @param operation 実行した操作の名前
     * @return 生成または取得した T オブジェクト
     */
    private static <T> T required(T value, String operation) {
        if (value == null) {
            throw new IllegalStateException(operation + " returned no entity");
        }
        return value;
    }

    /**
     * {@.ja
     * DDS 操作の戻りコードを確認します。
     * }
     *
     * @param status 操作が返したステータスコード
     * @param operation 実行した操作の名前
     */
    private static void check(int status, String operation) {
        if (status != RETCODE_OK.value) {
            throw new IllegalStateException(operation + " failed: " + status);
        }
    }
}
