package jp.go.aist.rtm.RTC.bridge;

import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

import org.omg.CORBA.MARSHAL;
import org.omg.CORBA.portable.InputStream;
import org.omg.CORBA.portable.OutputStream;

import RTC.ConnectorProfile;
import RTC.ConnectorProfileHolder;
import RTC.PortService;
import RTC.ReturnCode_t;
import _SDOPackage.NVListHolder;
import jp.go.aist.rtm.Constants;
import jp.go.aist.rtm.RTC.InPortConsumerFactory;
import jp.go.aist.rtm.RTC.InPortProviderFactory;
import jp.go.aist.rtm.RTC.bridge.TimedLongTopicBridge.TopicProcess;
import jp.go.aist.rtm.RTC.buffer.BufferBase;
import jp.go.aist.rtm.RTC.port.ConnectorBase;
import jp.go.aist.rtm.RTC.port.ConnectorDataListenerType;
import jp.go.aist.rtm.RTC.port.ConnectorListeners;
import jp.go.aist.rtm.RTC.port.EncapsOutputStreamExt;
import jp.go.aist.rtm.RTC.port.InPortConnector;
import jp.go.aist.rtm.RTC.port.InPortConsumer;
import jp.go.aist.rtm.RTC.port.InPortProvider;
import jp.go.aist.rtm.RTC.port.OutPortConnector;
import jp.go.aist.rtm.RTC.port.ReturnCode;
import jp.go.aist.rtm.RTC.util.DataRef;
import jp.go.aist.rtm.RTC.util.NVUtil;
import jp.go.aist.rtm.RTC.util.ORBUtil;
import jp.go.aist.rtm.RTC.util.Properties;

/** Topic transports for single-port OpenRTM push connectors. */
public final class TopicPortTransport {
    /**
     * {@.ja
     * インスタンス化を禁止します。
     * }
     */
    private TopicPortTransport() {
    }

    /**
     * {@.ja
     * ローカル設定で有効化されたトピックトランスポートを登録します。
     * }
     */
    public static void register() {
        InPortConsumerFactory<InPortConsumer, String> consumers = InPortConsumerFactory.instance();
        InPortProviderFactory<InPortProvider, String> providers = InPortProviderFactory.instance();
        for (String backend : Arrays.asList("ros1", "ros2", "dds", "opendds")) {
            String setting = "opendds".equals(backend) ? "openrtm.opendds.classpath" : "openrtm.topic.helper";
            if (System.getProperty(setting, "").trim().isEmpty()) {
                continue;
            }
            consumers.addFactory(backend, () -> new Publisher(backend), object -> ((Publisher) object).close());
            providers.addFactory(backend, () -> new Subscriber(backend), object -> ((Subscriber) object).close());
        }
    }

    /**
     * {@.ja
     * 識別子がトピックトランスポートに対応しているかを判定します。
     * }
     *
     * @param name 対象を識別する名前
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     */
    public static boolean isTopicTransport(String name) {
        return "ros1".equals(name) || "ros2".equals(name) || "dds".equals(name) || "opendds".equals(name);
    }

    /**
     * {@.ja
     * ポート型を確認して単一ポートのトピックコネクタを作成します。
     * }
     *
     * @param port 対象ポートまたは通信ポート番号
     * @param name 対象を識別する名前
     * @param backend 使用する通信方式
     * @param settings 処理に使用する設定
     * @return RTC の処理結果を示す戻りコード
     */
    public static ReturnCode_t connect(PortService port, String name, String backend, Properties settings) {
        if (port == null || !isTopicTransport(backend)) {
            return ReturnCode_t.BAD_PARAMETER;
        }
        String type = datatype(new NVListHolder(port.get_port_profile().properties));
        if (type.isEmpty() || ("opendds".equals(backend) && !"TimedLong".equals(type))) {
            return ReturnCode_t.UNSUPPORTED;
        }
        Properties properties = settings == null ? new Properties() : new Properties(settings);
        properties.setProperty("dataport.interface_type", backend);
        properties.setProperty("dataport.dataflow_type", "push");
        properties.setProperty("dataport.topic.type", type);
        NVListHolder values = new NVListHolder();
        NVUtil.copyFromProperties(values, properties);
        return port.connect(new ConnectorProfileHolder(
                new ConnectorProfile(name, "", new PortService[]{port}, values.value)));
    }

    /**
     * {@.ja
     * コネクタのデータ型とマーシャリング方式がポートで使用できるかを判定します。
     * }
     *
     * @param connector 対象のコネクタ
     * @param port 対象ポートまたは通信ポート番号
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     */
    public static boolean matchesType(NVListHolder connector, NVListHolder port) {
        String expected = datatype(port);
        return !expected.isEmpty() && expected.equals(NVUtil.toString(connector, "dataport.topic.type"))
                && supportedMarshaling(connector, "dataport.marshaling_type")
                && supportedMarshaling(connector, "dataport.in.marshaling_type")
                && supportedMarshaling(connector, "dataport.out.marshaling_type");
    }

    /**
     * {@.ja
     * 指定した設定が既定の CORBA マーシャリングを許可するかを判定します。
     * }
     *
     * @param properties 参照するプロパティ
     * @param key 設定またはデータを検索するキー
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     */
    private static boolean supportedMarshaling(NVListHolder properties, String key) {
        String value = NVUtil.toString(properties, key);
        return value.isEmpty() || "corba".equals(value);
    }

    /**
     * {@.ja
     * トピック名、転送方式、ドメインおよび QoS 設定を検証します。
     * }
     *
     * @param backend 使用する通信方式
     * @param properties 参照するプロパティ
     */
    public static void validateOptions(String backend, Properties properties) {
        Properties topic = properties.getNode("dataport.topic");
        int depth = Integer.parseInt(topic.getProperty("depth", "10"));
        int domain = Integer.parseInt(topic.getProperty("domain", "0"));
        String reliability = topic.getProperty("reliability", "reliable");
        String durability = topic.getProperty("durability", "volatile");
        if (!isTopicTransport(backend) || !"push".equals(properties.getProperty("dataport.dataflow_type"))
                || topic.getProperty("name").trim().isEmpty() || depth < 1 || depth > 4096 || domain < 0 || domain > 232
                || !Arrays.asList("reliable", "best_effort").contains(reliability)
                || !Arrays.asList("volatile", "transient_local").contains(durability)
                || ("ros1".equals(backend) && !"reliable".equals(reliability))) {
            throw new IllegalArgumentException("Invalid topic name, flow or QoS for " + backend);
        }
    }

    /**
     * {@.ja
     * ポートのリポジトリー ID に対応するトピックのデータ型を取得します。
     * }
     *
     * @param profile 処理対象のプロファイル
     * @return 生成または取得した文字列
     */
    private static String datatype(NVListHolder profile) {
        String id = NVUtil.toString(profile, "dataport.data_type");
        for (String type : Arrays.asList("TimedLong", "TimedDouble", "TimedBoolean")) {
            if (type.equals(id) || ("IDL:RTC/" + type + ":1.0").equals(id)) {
                return type;
            }
        }
        return "";
    }

    /**
     * {@.ja
     * 送信側と受信側で共通のヘルパー起動と終了を管理します。
     * }
     */
    private abstract static class Endpoint {
        final String backend;
        volatile TopicProcess process;
        String type;

        /**
         * {@.ja
         * 指定したトランスポート用のエンドポイントを生成します。
         * }
         *
         * @param backend 使用する通信方式
         */
        Endpoint(String backend) {
            this.backend = backend;
        }

        /**
         * {@.ja
         * コネクタ設定を検証し、ローカル設定で選んだ実行環境からヘルパーを起動します。
         * }
         *
         * @param values 設定、転送または変換の対象となる値の一覧
         * @param publish 送信側として動作するかどうか
         * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
         */
        final boolean open(NVListHolder values, boolean publish) {
            Properties properties = NVUtil.toProperties(values);
            String helper = System.getProperty("openrtm.topic.helper", "");
            String python = System.getProperty("openrtm.topic.python", "python3");
            Properties topic = properties.getNode("dataport.topic");
            String name = topic.getProperty("name").trim();
            type = topic.getProperty("type");
            try {
                validateOptions(backend, properties);
                int depth = Integer.parseInt(topic.getProperty("depth", "10"));
                int domain = Integer.parseInt(topic.getProperty("domain", "0"));
                String reliability = topic.getProperty("reliability", "reliable");
                String durability = topic.getProperty("durability", "volatile");
                if (!backend.equals(properties.getProperty("dataport.interface_type"))) {
                    return false;
                }
                ProcessBuilder command;
                if ("opendds".equals(backend)) {
                    String classpath = System.getProperty("openrtm.opendds.classpath", "");
                    String config = System.getProperty("openrtm.opendds.config", "");
                    if (classpath.isEmpty() || config.isEmpty() || !"TimedLong".equals(type)) {
                        return false;
                    }
                    String java = System.getProperty("openrtm.opendds.java",
                            new java.io.File(System.getProperty("java.home"), "bin/java").getPath());
                    command = new ProcessBuilder(java, "-cp", classpath, "OpenRtmDdsEndpoint", config,
                            publish ? "publish" : "subscribe", name, Integer.toString(depth),
                            Integer.toString(domain), reliability, durability);
                } else if (helper.isEmpty()) {
                    return false;
                } else {
                    command = new ProcessBuilder(python, "-u", helper,
                        "--backend", backend, "--direction", publish ? "publish" : "subscribe", "--topic", name,
                        "--depth", Integer.toString(depth), "--domain", Integer.toString(domain),
                        "--reliability", reliability, "--durability", durability, "--type", type);
                }
                process = new TopicProcess(publish, depth, command);
                return true;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            } catch (IOException | IllegalArgumentException e) {
                return false;
            }
        }

        /**
         * {@.ja
         * ヘルパーを停止してエンドポイントから切り離します。
         * }
         */
        void close() {
            TopicProcess current = process;
            process = null;
            if (current != null) {
                current.close();
            }
        }
    }

    /**
     * {@.ja
     * RTC の CDR データをトピックへの送信キューに渡します。
     * }
     */
    private static final class Publisher extends Endpoint implements InPortConsumer {
        /**
         * {@.ja
         * 指定したトランスポートの送信側を生成します。
         * }
         *
         * @param backend 使用する通信方式
         */
        Publisher(String backend) { super(backend); }
        /**
         * {@.ja
         * コネクタの購読時に読み込むため、ここでは設定を適用しません。
         * }
         *
         * @param properties 参照するプロパティ
         */
        @Override public void init(Properties properties) { }
        /**
         * {@.ja
         * ヘルパーが送信を担当するため、コネクタの参照を保持しません。
         * }
         *
         * @param connector 対象のコネクタ
         */
        @Override public void setConnector(OutPortConnector connector) { }
        /**
         * {@.ja
         * トピック経由で送信するため、対向側の CORBA 参照を公開しません。
         * }
         *
         * @param properties 参照するプロパティ
         */
        @Override public void publishInterfaceProfile(NVListHolder properties) { }
        /**
         * {@.ja
         * コネクタ設定からトピックの送信ヘルパーを開始します。
         * }
         *
         * @param properties 参照するプロパティ
         * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
         */
        @Override public boolean subscribeInterface(NVListHolder properties) { return open(properties, true); }
        /**
         * {@.ja
         * 接続解除に伴って送信ヘルパーを停止します。
         * }
         *
         * @param properties 参照するプロパティ
         */
        @Override public void unsubscribeInterface(NVListHolder properties) { close(); }

        /**
         * {@.ja
         * CDR の時刻と値を読み取り、ヘルパーの送信キューに追加します。
         * }
         *
         * @param data 処理対象のデータ
         * @return 生成または取得した ReturnCode オブジェクト
         */
        @Override public ReturnCode put(OutputStream data) {
            TopicProcess current = process;
            if (current == null || !current.healthy()) {
                return ReturnCode.CONNECTION_LOST;
            }
            try {
                InputStream input = data.create_input_stream();
                String stamp = Integer.toUnsignedString(input.read_ulong()) + "\t" + input.read_ulong();
                String value;
                switch (type) {
                    case "TimedLong": value = Integer.toString(input.read_long()); break;
                    case "TimedDouble": value = Double.toString(input.read_double()); break;
                    case "TimedBoolean": value = input.read_boolean() ? "1" : "0"; break;
                    default: return ReturnCode.PORT_ERROR;
                }
                current.offer(stamp + "\t" + value);
                return ReturnCode.PORT_OK;
            } catch (MARSHAL e) {
                return ReturnCode.PORT_ERROR;
            }
        }
    }

    /**
     * {@.ja
     * トピックから受信したデータを RTC の入力バッファーへ渡します。
     * }
     */
    private static final class Subscriber extends Endpoint implements InPortProvider {
        private BufferBase<OutputStream> buffer;
        private ConnectorBase.ConnectorInfo profile;
        private ConnectorListeners listeners;
        private Thread worker;
        private boolean littleEndian;

        /**
         * {@.ja
         * 指定したトランスポートの受信側を生成します。
         * }
         *
         * @param backend 使用する通信方式
         */
        Subscriber(String backend) { super(backend); }
        /**
         * {@.ja
         * インターフェース公開時に読み込むため、ここでは設定を適用しません。
         * }
         *
         * @param properties 参照するプロパティ
         */
        @Override public void init(Properties properties) { }
        /**
         * {@.ja
         * 受信フレームを書き込む入力バッファーを設定します。
         * }
         *
         * @param buffer データの格納先バッファー
         */
        @Override public void setBuffer(BufferBase<OutputStream> buffer) { this.buffer = buffer; }
        /**
         * {@.ja
         * トピック経由で受信するため、対向側の CORBA 参照を公開しません。
         * }
         *
         * @param properties 参照するプロパティ
         */
        @Override public void publishInterfaceProfile(NVListHolder properties) { }
        /**
         * {@.ja
         * コネクタのバイト順を取得し、受信ヘルパーを開始します。
         * }
         *
         * @param properties 参照するプロパティ
         * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
         */
        @Override public boolean publishInterface(NVListHolder properties) {
            String endian = NVUtil.toString(properties, "dataport.serializer.cdr.endian");
            String selected = endian.split(",", -1)[0].trim();
            if (Constants.JACORB && "little".equalsIgnoreCase(selected)) {
                return false;
            }
            littleEndian = selected.isEmpty() ? !Constants.JACORB : "little".equalsIgnoreCase(selected);
            return open(properties, false);
        }
        /**
         * {@.ja
         * 受信時に通知するリスナーとコネクタ情報を設定します。
         * }
         *
         * @param profile 処理対象のプロファイル
         * @param listeners コネクタのイベントリスナー一覧
         */
        @Override public void setListener(ConnectorBase.ConnectorInfo profile, ConnectorListeners listeners) {
            this.profile = profile;
            this.listeners = listeners;
        }
        /**
         * {@.ja
         * 受信キューから入力バッファーへ転送するスレッドを起動します。
         * }
         *
         * @param connector 対象のコネクタ
         */
        @Override public void setConnector(InPortConnector connector) {
            TopicProcess current = process;
            worker = new Thread(() -> transfer(current), "topic-port-subscriber");
            worker.setDaemon(true);
            worker.start();
        }
        /**
         * {@.ja
         * 受信フレームを読み出して CDR に戻し、バッファーへの書き込み結果を通知します。
         * }
         *
         * @param current 現在の状態または計測値
         */
        private void transfer(TopicProcess current) {
            try {
                while (current.healthy() && !Thread.currentThread().isInterrupted()) {
                    String line = current.queue.poll(200, TimeUnit.MILLISECONDS);
                    if (line == null) {
                        continue;
                    }
                    DataRef<OutputStream> data = new DataRef<>(decode(line));
                    notifyData(ConnectorDataListenerType.ON_RECEIVED, data);
                    switch (buffer.write(data.v)) {
                        case BUFFER_OK: notifyData(ConnectorDataListenerType.ON_BUFFER_WRITE, data); break;
                        case BUFFER_FULL: notifyData(ConnectorDataListenerType.ON_RECEIVER_FULL, data); break;
                        case TIMEOUT: notifyData(ConnectorDataListenerType.ON_RECEIVER_TIMEOUT, data); break;
                        default: notifyData(ConnectorDataListenerType.ON_RECEIVER_ERROR, data);
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IllegalArgumentException e) {
                current.close();
            }
        }
        /**
         * {@.ja
         * テキストで受け取った時刻と値を、指定したバイト順の CDR に変換します。
         * }
         *
         * @param line 読み取った 1 行のテキスト
         * @return 生成または取得した OutputStream オブジェクト
         */
        private OutputStream decode(String line) {
            String[] fields = line.split("\\t", -1);
            if (fields.length != 3) {
                throw new IllegalArgumentException("Invalid topic sample");
            }
            int nsec = Integer.parseInt(fields[1]);
            if (nsec < 0 || nsec >= 1_000_000_000) {
                throw new IllegalArgumentException("Invalid topic sample timestamp");
            }
            OutputStream data = new EncapsOutputStreamExt(ORBUtil.getOrb(), littleEndian);
            data.write_ulong(Integer.parseUnsignedInt(fields[0]));
            data.write_ulong(nsec);
            switch (type) {
                case "TimedLong": data.write_long(Integer.parseInt(fields[2])); break;
                case "TimedDouble":
                    String value = fields[2];
                    if ("nan".equals(value)) {
                        value = "NaN";
                    } else if ("inf".equals(value) || "-inf".equals(value)) {
                        value = value.replace("inf", "Infinity");
                    }
                    data.write_double(Double.parseDouble(value));
                    break;
                case "TimedBoolean":
                    if (!"0".equals(fields[2]) && !"1".equals(fields[2])) {
                        throw new IllegalArgumentException("Invalid Boolean topic sample");
                    }
                    data.write_boolean("1".equals(fields[2]));
                    break;
                default: throw new IllegalArgumentException("Unsupported topic sample type");
            }
            return data;
        }
        /**
         * {@.ja
         * コネクタのデータリスナーへ指定イベントを通知します。
         * }
         *
         * @param event 処理対象のイベント
         * @param data 処理対象のデータ
         */
        private void notifyData(int event, DataRef<OutputStream> data) {
            listeners.connectorData_[event].notify(profile, data);
        }
        /**
         * {@.ja
         * 受信スレッドに割り込み、ヘルパーを停止します。
         * }
         */
        @Override void close() {
            if (worker != null) {
                worker.interrupt();
            }
            super.close();
        }
    }
}
