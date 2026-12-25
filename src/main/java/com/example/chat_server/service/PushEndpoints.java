package com.example.chat_server.service;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;

// Server tự POST tới endpoint do client đưa lên, nên chỉ nhận đúng các dịch vụ push đã biết (chống SSRF)
final class PushEndpoints {

    private static final int MAX_LENGTH = 2048;
    private static final String FCM = "fcm.googleapis.com";
    private static final List<String> PARENT_DOMAINS =
            List.of(".push.services.mozilla.com", ".push.apple.com", ".notify.windows.com");

    static boolean isAllowed(String endpoint) {
        if (endpoint == null || endpoint.length() > MAX_LENGTH) {
            return false;
        }
        URI uri;
        try {
            uri = new URI(endpoint);
        } catch (URISyntaxException e) {
            return false;
        }
        String host = uri.getHost();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getRawUserInfo() != null
                || (uri.getPort() != -1 && uri.getPort() != 443)) {
            return false;
        }
        String name = host.toLowerCase(Locale.ROOT);
        return name.equals(FCM) || PARENT_DOMAINS.stream().anyMatch(name::endsWith);
    }

    private PushEndpoints() {}
}
