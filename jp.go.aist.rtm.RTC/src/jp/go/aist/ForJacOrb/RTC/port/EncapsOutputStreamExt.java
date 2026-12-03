package jp.go.aist.rtm.RTC.port;
/**
 * {@.ja EncapsOutputStreamの拡張クラス。}
 * {@.en Expansion class of EncapsOutputStream}
 */

import org.jacorb.orb.CDROutputStream;
import org.omg.CORBA.ORB;


public class EncapsOutputStreamExt extends CDROutputStream {
    /**
     * {@.ja コンストラクタ}
     * {@.en Constructor}
     * <p>
     *
     */
    public EncapsOutputStreamExt(org.omg.CORBA.ORB orb, boolean isLittleEndian) {
        super(orb);
    }

    /**
     * {@.ja ストリームの内容を配列で取得する。}
     * {@.en Gets the content of the stream in the array.}
     * <p>
     */
    public final byte[] getByteArray(){
        return getBufferCopy();
    }

    /**
     * {@.ja 指定したバイト順で生の CDR フレームを読み取るストリームを作成します。}
     * {@.en Creates a stream for a raw CDR frame with the specified byte order.}
     *
     * @param orb ORB used to decode the frame
     * @param frame raw CDR bytes
     * @param littleEndian whether the frame uses little endian
     * @return input stream positioned at the start of the frame
     */
    static org.omg.CORBA.portable.InputStream openFrame(
            org.omg.CORBA.ORB orb, byte[] frame, boolean littleEndian) {
        return new org.jacorb.orb.CDRInputStream(orb, frame, littleEndian);
    }
}
