package studio.slidebranch.shared;

import java.net.URI;
import java.util.regex.Pattern;

public record CloudEndpoint(URI origin) {
    private static final Pattern IPV4 = Pattern.compile("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}");

    public static CloudEndpoint fromEnvironment(String addressVariable, String fallback) {
        return fromEnvironment(addressVariable, fallback, "false");
    }

    public static CloudEndpoint fromEnvironment(String addressVariable, String fallback, String allowHttpFallback) {
        String address = Environment.get(addressVariable, Environment.get("SLIDEBRANCH_CLOUD_ORIGIN", fallback));
        String allowHttp = Environment.get("SLIDEBRANCH_CLOUD_ALLOW_HTTP", allowHttpFallback);
        if (!"true".equalsIgnoreCase(allowHttp) && !"false".equalsIgnoreCase(allowHttp)) {
            throw new IllegalArgumentException("SLIDEBRANCH_CLOUD_ALLOW_HTTP 必须为 true 或 false。");
        }
        if (address.isEmpty()) {
            return new CloudEndpoint(null);
        }
        URI origin = URI.create(address);
        String host = origin.getHost();
        if (host == null || origin.getRawUserInfo() != null || origin.getRawQuery() != null
                || origin.getRawFragment() != null || origin.getPort() == 0 || origin.getPort() > 65_535
                || (!origin.getRawPath().isEmpty() && !origin.getRawPath().equals("/"))) {
            throw new IllegalArgumentException(addressVariable + " 必须是云服务根地址。");
        }
        boolean secure = "https".equalsIgnoreCase(origin.getScheme());
        boolean allowedHttp = "http".equalsIgnoreCase(origin.getScheme()) && ("127.0.0.1".equals(host)
                || (Boolean.parseBoolean(allowHttp) && IPV4.matcher(host).matches()));
        if (!secure && !allowedHttp) {
            throw new IllegalArgumentException(addressVariable
                    + " 须使用 HTTPS 或 127.0.0.1。测试公开 IPv4 HTTP 时请设置 SLIDEBRANCH_CLOUD_ALLOW_HTTP=true。");
        }
        return new CloudEndpoint(origin);
    }

    public boolean availableOnNetwork() {
        return origin != null && ("https".equalsIgnoreCase(origin.getScheme())
                || !origin.getHost().startsWith("127."));
    }
}
