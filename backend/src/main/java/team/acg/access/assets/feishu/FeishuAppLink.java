package team.acg.access.assets.feishu;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

final class FeishuAppLink {
    private static final String WEB_APP_OPEN = "https://applink.feishu.cn/client/web_app/open";

    private FeishuAppLink() {}

    static String build(String appId, String publicBaseUrl, String actionPath) {
        String path = text(actionPath);
        if (path.isEmpty()) return "";
        if (path.startsWith("http://") || path.startsWith("https://")) return path;
        if (!path.startsWith("/")) path = "/" + path;
        String id = text(appId);
        if (id.isEmpty()) {
            String base = trimTrailingSlash(text(publicBaseUrl));
            return base.isEmpty() ? "" : base + path;
        }
        return WEB_APP_OPEN + "?appId=" + encode(id) + "&path=" + encode(path);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String trimTrailingSlash(String value) {
        String result = text(value);
        while (result.endsWith("/")) result = result.substring(0, result.length() - 1);
        return result;
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }
}
