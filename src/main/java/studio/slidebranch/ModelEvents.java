package studio.slidebranch;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.function.Function;

final class ModelEvents {
    private static final int MAX_STREAM_CHARS = 2 * 1024 * 1024;

    private ModelEvents() {}

    static <T> T read(InputStream stream, Function<String, T> acceptEvent) throws IOException {
        var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
        var line = new StringBuilder();
        var data = new StringBuilder();
        boolean afterCarriageReturn = false;
        for (int count = 0; count < MAX_STREAM_CHARS; count++) {
            int next = reader.read();
            if (next < 0) break;
            if (next == '\n' && afterCarriageReturn) {
                afterCarriageReturn = false;
                continue;
            }
            afterCarriageReturn = next == '\r';
            if (next != '\n' && !afterCarriageReturn) {
                line.append((char) next);
                continue;
            }
            if (line.isEmpty() && !data.isEmpty()) {
                T result = acceptEvent.apply(data.toString());
                if (result != null) return result;
                data.setLength(0);
            } else if (line.indexOf("data:") == 0) {
                if (!data.isEmpty()) data.append('\n');
                data.append(line.substring(5).stripLeading());
            }
            line.setLength(0);
        }
        throw new Problem(502, "组件生成服务没有返回完整结果，连接可能已中断。请重试。");
    }
}
