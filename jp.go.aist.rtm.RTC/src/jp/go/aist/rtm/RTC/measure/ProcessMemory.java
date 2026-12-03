package jp.go.aist.rtm.RTC.measure;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinNT.HANDLE;
import com.sun.jna.win32.StdCallLibrary;

/**
 * {@.ja
 * OS に応じて現在のプロセスのプライベートメモリ量を計測します。
 * }
 */
final class ProcessMemory {
    private static final double BYTES_PER_MIB = 1024.0 * 1024.0;
    private static final Path SMAPS_ROLLUP = Paths.get("/proc/self/smaps_rollup");
    private static final Path SMAPS = Paths.get("/proc/self/smaps");

    /**
     * {@.ja
     * インスタンス化を禁止します。
     * }
     */
    private ProcessMemory() {
    }

    /**
     * {@.ja
     * 利用できる OS の情報からプライベートメモリ量を MiB 単位で取得します。
     * }
     *
     * @return 取得または計算した値
     */
    static Double readMiB() {
        try {
            if (Platform.isWindows()) {
                return readWindows();
            }
            if (Platform.isLinux()) {
                Double rollup = readLinux(SMAPS_ROLLUP);
                return rollup != null ? rollup : readLinux(SMAPS);
            }
        } catch (RuntimeException | LinkageError e) {
            // A platform API may be unavailable even on a supported OS.
        }
        return null;
    }

    /**
     * {@.ja
     * Linux の procfs にあるメモリ明細を読み取ります。
     * }
     *
     * @param source 処理対象データの取得元
     * @return 取得または計算した値
     */
    private static Double readLinux(Path source) {
        try (BufferedReader reader = Files.newBufferedReader(source, StandardCharsets.US_ASCII)) {
            return readPrivatePages(reader);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * {@.ja
     * Linux のプライベートページに相当する値を集計します。
     * }
     *
     * @param reader データを読み取るリーダー
     * @return 取得または計算した値
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    static Double readPrivatePages(BufferedReader reader) throws IOException {
        long privateKiB = 0;
        boolean clean = false;
        boolean dirty = false;
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.startsWith("Private_Clean:") || line.startsWith("Private_Dirty:")) {
                String[] fields = line.substring(line.indexOf(':') + 1).trim().split("\\s+");
                if (fields.length != 2 || !"kB".equals(fields[1])) {
                    return null;
                }
                try {
                    long pages = Long.parseLong(fields[0]);
                    if (pages < 0) {
                        return null;
                    }
                    privateKiB = Math.addExact(privateKiB, pages);
                } catch (NumberFormatException | ArithmeticException e) {
                    return null;
                }
                clean |= line.startsWith("Private_Clean:");
                dirty |= line.startsWith("Private_Dirty:");
            }
        }
        return clean && dirty ? privateKiB / 1024.0 : null;
    }

    /**
     * {@.ja
     * Windows のプロセスメモリカウンターからプライベート使用量を取得します。
     * }
     *
     * @return 取得または計算した値
     */
    private static Double readWindows() {
        // PROCESS_MEMORY_COUNTERS_EX is two DWORDs followed by nine SIZE_T fields.
        int privateUsageOffset = 8 + 8 * Native.SIZE_T_SIZE;
        int size = privateUsageOffset + Native.SIZE_T_SIZE;
        Counters counters = new Counters(size);
        try {
            counters.clear();
            counters.setInt(0, size);
            if (!Psapi.INSTANCE.GetProcessMemoryInfo(Kernel32.INSTANCE.GetCurrentProcess(), counters, size)) {
                return null;
            }
            long bytes = Native.SIZE_T_SIZE == 8 ? counters.getLong(privateUsageOffset)
                    : Integer.toUnsignedLong(counters.getInt(privateUsageOffset));
            return bytes >= 0 ? bytes / BYTES_PER_MIB : null;
        } finally {
            counters.close();
        }
    }

    /**
     * {@.ja
     * Windows のプロセスメモリ照会用に確保したネイティブ領域を管理します。
     * }
     */
    private static final class Counters extends Memory implements AutoCloseable {
        /**
         * {@.ja
         * 指定サイズのネイティブカウンター領域を確保します。
         * }
         *
         * @param size 対象のサイズまたは件数
         */
        Counters(long size) {
            super(size);
        }

        /**
         * {@.ja
         * 確保済みのネイティブメモリを解放します。
         * }
         */
        @Override
        public void close() {
            dispose();
        }
    }

    /**
     * {@.ja
     * Windows の PSAPI メモリ取得関数を JNA に公開します。
     * }
     */
    public interface Psapi extends StdCallLibrary {
        Psapi INSTANCE = (Psapi) Native.loadLibrary("Psapi", Psapi.class);

        /**
         * {@.ja
         * 対象プロセスのメモリカウンターをネイティブ領域に書き込みます。
         * }
         *
         * @param process 起動した子プロセス
         * @param counters 取得したカウンタ値
         * @param size 対象のサイズまたは件数
         * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
         */
        boolean GetProcessMemoryInfo(HANDLE process, Memory counters, int size);
    }
}
