package com.cyanbukkit.observer.config;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/** Normalizes an OpenAI-compatible base or full Chat Completions endpoint. */
public final class ApiEndpoint {
    private ApiEndpoint() { }

    public static URI normalize(String address, boolean allowLocalhostHttp) {
        return normalize(address, allowLocalhostHttp, false);
    }

    public static URI normalize(String address, boolean allowLocalhostHttp, boolean allowHttp) {
        try {
            if (address == null || address.length() > 2048) throw invalid();
            URI uri = new URI(address.strip());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost();
            if (host == null || host.isBlank() || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || uri.isOpaque() || uri.getPort() == 0 || uri.getPort() > 65535) throw invalid();
            boolean local = host.equalsIgnoreCase("localhost") || host.equals("127.0.0.1")
                    || host.equals("[::1]") || host.equals("::1");
            if (!scheme.equals("https") && !(scheme.equals("http") && (allowHttp || local && allowLocalhostHttp)))
                throw new IllegalArgumentException("HTTP 未授权：请在隐私页开启「允许 HTTP 明文传输」并保存；推荐使用 HTTPS。");
            String path = uri.getRawPath();
            if (path == null) path = "";
            // Reject ambiguous encoded separators/dot segments rather than silently changing destinations.
            if (path.indexOf('%') >= 0 || path.contains("//") || path.contains("\\")) throw invalid();
            for (String segment : path.split("/")) if (segment.equals(".") || segment.equals("..")) throw invalid();
            while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
            if (path.isEmpty()) path = "/v1";
            if (!path.endsWith("/chat/completions")) path += "/chat/completions";
            return new URI(scheme, null, host, uri.getPort(), path, null, null);
        } catch (URISyntaxException e) {
            throw invalid(); // Never echo a URL, which may contain a credential.
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("API 地址无效：请填写 HTTP(S) /v1 基址或 /chat/completions 完整地址，不含凭据、查询或片段。");
    }
}
