package jp.go.aist.rtm.RTC.port;
/**
 * {@.ja EncapsOutputStreamの拡張クラス (rustorb 用)。}
 * {@.en Expansion class of EncapsOutputStream (for rustorb)}
 */

import org.rustorb.CdrOutputStream;


public class EncapsOutputStreamExt extends CdrOutputStream {
    /**
     * {@.ja コンストラクタ}
     * {@.en Constructor}
     * <p>
     *
     */
    public EncapsOutputStreamExt(org.omg.CORBA.ORB orb, boolean isLittleEndian) {
        super(orb, isLittleEndian);
    }

    /**
     * {@.ja ストリームの内容を配列で取得する。}
     * {@.en Gets the content of the stream in the array.}
     * <p>
     */
    public final byte[] getByteArray(){
        return toByteArray();
    }
}
