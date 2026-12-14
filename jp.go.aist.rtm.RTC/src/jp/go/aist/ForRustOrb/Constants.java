package jp.go.aist.rtm;

/**
 * {@.ja rustorb 用の定数}
 * {@.en Constants for rustorb}
 */
public interface Constants {

    public static final String SERVER_HOST = "jp.go.aist.rtm.rustorb.ServerHost";
    public static final String SERVER_PORT = "jp.go.aist.rtm.rustorb.ServerPort";
    public static final String LISTENER_PORT = "jp.go.aist.rtm.rustorb.ServerPort";
    
    /**
     * {@.ja Managerのデフォルト・コンフィグレーションのファイル・パス}
     * {@.en The default configuration file path for manager}
     */
    public static final String[] CONFIG_FILE_PATH = {
        "./rtc.conf",
        "/etc/rtc.conf",
        "/etc/rtc/rtc.conf",
        "/usr/local/etc/rtc.conf",
        "/usr/local/etc/rtc/rtc.conf",
        null
    };
    /**
     * {@.ja 対応してるエンディアン}
     * {@.en supported endian}
     */
    public static final String[] SUPPORTED_CDR_ENDIAN = {
        "little",
        "big",
        null
    };
}
