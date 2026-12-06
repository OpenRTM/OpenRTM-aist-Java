package jp.go.aist.rtm.RTC.util;

import java.util.Properties;

import org.omg.CORBA.ORB;

/**
 * {@.ja ORBオブジェクトを生成、管理するクラス}
 * {@.en Class that generates, and manages ORB object}
 */
public class ORBUtil {

    private static ORB orb = null;

    /**
     * {@.ja ORBオブジェクトを取得する}
     * {@.en Gets ORB object}
     * 
     * @return 
     *   {@.ja ORBオブジェクト}
     *   {@.en ORB object}
     */
    public static ORB getOrb() {
        return getOrb(null);
    }

    /**
     * {@.ja 管理しているORBオブジェクトをクリアする}
     * {@.en Clears the managed ORB object}
     * 
     */
    public static void clearOrb() {
        orb = null;        
    }

    /**
     * {@.ja ORBオブジェクトを取得する}
     * {@.en Gets ORB object}
     *
     * @param args 
     *   {@.ja アプリケーションの main メソッドのコマンド行引数}
     *   {@.en command-line arguments for the application's main method}
     * 
     * @return 
     *   {@.ja ORBオブジェクト}
     *   {@.en ORB object}
     */
    public static ORB getOrb(String[] args) {
        return getOrb(args, null);
    }
    /**
     * {@.ja 指定された引数に基づいてORBオブジェクトを生成後、取得する}
     * {@.en Generates the ORB object based on the specified argument, 
     * and gets it. }
     * <p>
     * {@.ja すでにORBオブジェクトが生成済みの場合は、それが取得される}
     * {@.en When the ORB object is generated, it is returned}
     * 
     * @param args 
     *   {@.ja ORBオブジェクト生成時の引数}
     *   {@.en Argument for ORB object generation}
     * @return 
     *    {@.ja ORBオブジェクト}
     *    {@.en ORB object}
     */
    public static ORB getOrb(String[] args, Properties prop) {
        
        if (orb == null) {
            orb = ORB.init(rustorbArgs(args, prop), prop);
        }
        
        return orb;
    }

    /**
     * {@.ja rustorb に渡す引数を作る。}
     * {@.en Makes the arguments for rustorb.}
     * <p>
     * {@.ja 空の引数を除き、Constants.SERVER_HOST / SERVER_PORT の
     * プロパティを -ORBendPoint giop:tcp:host:port にする。}
     * {@.en Drops empty arguments and turns the Constants.SERVER_HOST /
     * SERVER_PORT properties into -ORBendPoint giop:tcp:host:port.}
     */
    private static String[] rustorbArgs(String[] args, Properties prop) {
        java.util.ArrayList<String> list = new java.util.ArrayList<String>();
        if (args != null) {
            for (String a : args) {
                if (a != null && !a.trim().equals("")) {
                    list.add(a.trim());
                }
            }
        }
        if (prop != null) {
            String host = prop.getProperty(jp.go.aist.rtm.Constants.SERVER_HOST);
            String port = prop.getProperty(jp.go.aist.rtm.Constants.SERVER_PORT);
            if (host != null || port != null) {
                if (host == null) {
                    host = "";
                }
                else if (host.indexOf(':') >= 0 && !host.startsWith("[")) {
                    host = "[" + host + "]";
                }
                list.add("-ORBendPoint");
                list.add("giop:tcp:" + host + ":" + (port == null ? "" : port));
            }
        }
        return list.toArray(new String[0]);
    }
}
