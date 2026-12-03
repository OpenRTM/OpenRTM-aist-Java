package jp.go.aist.rtm.RTC.port;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Consumer;
import java.util.function.Function;

import org.omg.CORBA.MARSHAL;
import org.omg.CORBA.portable.InputStream;

import jp.go.aist.rtm.RTC.util.ORBUtil;

/** Dispatches named events received through CSP rendezvous. */
public final class CSPEventPort extends CSPInPort {
    private final ConcurrentMap<String, Consumer<InputStream>> handlers = new ConcurrentHashMap<>();
    private final Object dispatchLock = new Object();

    /**
     * {@.ja
     * 指定名の CSP イベント入力ポートを作ります。
     * }
     *
     * @param name 対象を識別する名前
     */
    public CSPEventPort(String name) {
        this(name, "any");
    }

    /**
     * {@.ja
     * 指定名の CSP イベント入力ポートを作ります。
     * }
     *
     * @param name 対象を識別する名前
     * @param dataType ポートが扱うデータ型
     */
    public CSPEventPort(String name, String dataType) {
        super(name, dataType);
    }

    /**
     * {@.ja
     * ペイロードを使わないイベントとハンドラーを関連付けます。
     * }
     *
     * @param name 対象を識別する名前
     * @param handler イベントまたは出力の処理を担当するハンドラー
     */
    public void bindEvent0(String name, Runnable handler) {
        Objects.requireNonNull(handler, "handler");
        bind(name, ignored -> handler.run());
    }

    /**
     * {@.ja
     * CDR デコーダーを使うイベントとハンドラーを関連付けます。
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
        bind(name, input -> handler.accept(decoder.apply(input)));
    }

    /**
     * {@.ja
     * イベント名を検証し、対応するハンドラーを登録または置換します。
     * }
     *
     * @param name 対象を識別する名前
     * @param handler イベントまたは出力の処理を担当するハンドラー
     */
    private void bind(String name, Consumer<InputStream> handler) {
        if (name == null || name.trim().isEmpty()) {
            throw new IllegalArgumentException("Event name must not be empty");
        }
        handlers.put(name, handler);
    }

    /**
     * {@.ja
     * 指定したイベントに対するハンドラーが登録済みかを判定します。
     * }
     *
     * @param event 処理対象のイベント
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     */
    @Override
    boolean acceptEvent(String event) {
        return handlers.containsKey(event);
    }

    /**
     * {@.ja
     * CSP 入力を待ち、受信したフレームのイベントを呼び出します。
     * }
     *
     * @param timeoutMillis 待機時間（ミリ秒）
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     * @throws InterruptedException 待機中にスレッドが割り込まれた場合
     */
    public boolean readEvent(long timeoutMillis) throws InterruptedException {
        CSPManager.SelectedInput result = CSPManager.readOne(this, timeoutMillis);
        return result != null && result.dispatchEvent();
    }

    /**
     * {@.ja
     * コネクタのバイト順でフレームを開き、対応するイベントハンドラーを呼び出します。
     * }
     *
     * @param metadata データに付随する補足情報
     * @param frame 転送対象の CDR フレーム
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     */
    boolean dispatch(InputMetadata metadata, byte[] frame) {
        Consumer<InputStream> handler = handlers.get(metadata.event);
        if (handler == null) {
            return false;
        }
        try {
            InputStream input = EncapsOutputStreamExt.openFrame(ORBUtil.getOrb(), frame, metadata.littleEndian);
            synchronized (dispatchLock) {
                handler.accept(input);
            }
            return true;
        } catch (MARSHAL | IndexOutOfBoundsException e) {
            return false;
        }
    }
}
