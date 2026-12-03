package jp.go.aist.rtm.RTC.measure;

import java.util.Map;

/** Encodes the value types used by the measurement snapshot schema. */
final class SnapshotJson {
    /**
     * {@.ja
     * インスタンス化を禁止します。
     * }
     */
    private SnapshotJson() {
    }

    /**
     * {@.ja
     * 計測スナップショットを JSON 文字列に変換します。
     * }
     *
     * @param data 処理対象のデータ
     * @return 生成または取得した文字列
     */
    static String encode(Map<String, Object> data) {
        StringBuilder builder = new StringBuilder();
        append(builder, data);
        return builder.toString();
    }

    /**
     * {@.ja
     * 値の種類に応じて JSON 表現を追記します。
     * }
     *
     * @param builder 結果を組み立てるオブジェクト
     * @param value 設定、転送または変換の対象となる値
     */
    private static void append(StringBuilder builder, Object value) {
        if (value == null || value instanceof Number) {
            builder.append(value);
        } else if (value instanceof String) {
            quote(builder, (String) value);
        } else {
            builder.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                if (!first) {
                    builder.append(',');
                }
                first = false;
                quote(builder, (String) entry.getKey());
                builder.append(':');
                append(builder, entry.getValue());
            }
            builder.append('}');
        }
    }

    /**
     * {@.ja
     * 文字列に JSON の引用符と必要なエスケープを付けて追記します。
     * }
     *
     * @param builder 結果を組み立てるオブジェクト
     * @param text 解析または変換の対象となるテキスト
     */
    private static void quote(StringBuilder builder, String text) {
        builder.append('"');
        for (int i = 0; i < text.length(); ++i) {
            char character = text.charAt(i);
            if (character == '"' || character == '\\') {
                builder.append('\\').append(character);
            } else if (character < 0x20) {
                builder.append(String.format("\\u%04x", (int) character));
            } else {
                builder.append(character);
            }
        }
        builder.append('"');
    }
}
