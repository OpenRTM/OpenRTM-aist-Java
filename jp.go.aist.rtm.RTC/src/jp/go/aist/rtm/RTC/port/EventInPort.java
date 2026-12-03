package jp.go.aist.rtm.RTC.port;

import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Consumer;
import java.util.function.Function;

import org.omg.CORBA.MARSHAL;
import org.omg.CORBA.portable.InputStream;
import org.omg.CORBA.portable.OutputStream;

import RTC.ConnectorProfileHolder;
import RTC.ReturnCode_t;
import _SDOPackage.NVListHolder;
import jp.go.aist.rtm.RTC.connectorListener.ReturnCode;
import jp.go.aist.rtm.RTC.util.NVUtil;
import jp.go.aist.rtm.RTC.util.Properties;

/** Queues named incoming port events for dispatch by the owning RTC. */
public final class EventInPort extends InPortBase {
    private final ArrayBlockingQueue<Runnable> events;
    private final ConcurrentMap<String, Function<OutputStream, Runnable>> handlers = new ConcurrentHashMap<>();

    /**
     * {@.ja
     * 指定名とキュー容量でイベント入力ポートを初期化します。
     * }
     *
     * @param name 対象を識別する名前
     */
    public EventInPort(String name) {
        this(name, 8);
    }

    /**
     * {@.ja
     * 指定名とキュー容量でイベント入力ポートを初期化します。
     * }
     *
     * @param name 対象を識別する名前
     * @param capacity 格納できる最大件数
     */
    public EventInPort(String name, int capacity) {
        super(name, "any");
        events = new ArrayBlockingQueue<>(capacity);
        addConnectorDataListener(ConnectorDataListenerType.ON_RECEIVED, new ConnectorDataListener() {
            /**
             * {@.ja
             * コネクタプロファイルのイベント名とコネクタ名を確認してイベントをキューに入れます。
             * }
             *
             * @param info 対象から取得した情報
             * @param data 処理対象のデータ
             * @return 生成または取得した ReturnCode オブジェクト
             */
            @Override
            public ReturnCode operator(ConnectorBase.ConnectorInfo info, OutputStream data) {
                String name = info.properties.getProperty("fsm_event_name");
                if (!name.isEmpty() && !name.equals(info.name)) {
                    enqueue(name, data);
                }
                enqueue(info.name, data);
                return ReturnCode.NO_CHANGE;
            }
        });
    }

    /**
     * {@.ja
     * 登録済みハンドラーの実行をキューに入れます。
     * }
     *
     * @param name 対象を識別する名前
     * @param data 処理対象のデータ
     */
    private void enqueue(String name, OutputStream data) {
        Function<OutputStream, Runnable> binder = handlers.get(name);
        if (binder != null) {
            try {
                events.offer(binder.apply(data));
            } catch (MARSHAL e) {
                rtcout.println(jp.go.aist.rtm.RTC.log.Logbuf.WARN, "Invalid event payload for " + name);
            }
        }
    }

    /**
     * {@.ja
     * 引数なしイベントのハンドラーを登録します。
     * }
     *
     * @param name 対象を識別する名前
     * @param handler イベントまたは出力の処理を担当するハンドラー
     */
    public void bindEvent0(String name, Runnable handler) {
        Objects.requireNonNull(handler, "handler");
        bind(name, ignored -> handler);
    }

    /**
     * {@.ja
     * CDR デコーダーで引数を復元するイベントハンドラーを登録します。
     * }
     *
     * @param <T> 必須オブジェクトの型
     * @param name 対象を識別する名前
     * @param handler イベントまたは出力の処理を担当するハンドラー
     * @param decoder データのデコーダー
     */
    public <T> void bindEvent1(String name, Consumer<T> handler, Function<InputStream, T> decoder) {
        Objects.requireNonNull(handler, "handler");
        Objects.requireNonNull(decoder, "decoder");
        bind(name, data -> {
            T sample = decoder.apply(data.create_input_stream());
            return () -> handler.accept(sample);
        });
    }

    /**
     * {@.ja
     * 新しいイベント名とフレーム変換処理を関連付けます。
     * }
     *
     * @param name 対象を識別する名前
     * @param binder イベントをハンドラーに結び付けるオブジェクト
     */
    private void bind(String name, Function<OutputStream, Runnable> binder) {
        if (name == null || name.trim().isEmpty() || handlers.putIfAbsent(name, binder) != null) {
            throw new IllegalArgumentException("Invalid or duplicate event name: " + name);
        }
    }

    /** Dispatches the events waiting at the start of this call. */
    public synchronized int dispatchEvents() {
        int count = 0;
        int pending = events.size();
        while (count < pending) {
            Runnable event = events.poll();
            if (event == null) {
                break;
            }
            event.run();
            count++;
        }
        return count;
    }

    /**
     * {@.ja
     * キューの先頭にあるイベントを 1 件処理します。
     * }
     *
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     */
    @Override
    public synchronized boolean read() {
        Runnable event = events.poll();
        if (event == null) {
            return false;
        }
        event.run();
        return true;
    }

    /**
     * {@.ja
     * コネクタごとにイベント名を保持する入力コネクタを作ります。
     * }
     *
     * @param profile 処理対象のプロファイル
     * @param properties 参照するプロパティ
     * @param provider エンドポイントを公開するプロバイダー
     * @return 生成または取得した InPortConnector オブジェクト
     */
    @Override
    protected InPortConnector createConnector(ConnectorProfileHolder profile, Properties properties,
                                              InPortProvider provider) {
        NVListHolder values = new NVListHolder(profile.value.properties);
        String name = NVUtil.toString(values, "dataport.fsm_event_name");
        if (name.isEmpty()) {
            name = NVUtil.toString(values, "fsm_event_name");
        }
        Properties perConnection = new Properties(properties);
        perConnection.setProperty("fsm_event_name", name);
        return super.createConnector(profile, perConnection, provider);
    }
}
