package com.tvbox.android44.domain.model;

/** AI 提供方（OpenAI Chat Completions 兼容）。 */
public class AiProvider {
    public static final String CUSTOM_ID = "custom";
    public final String id;
    public final String name;
    public final String apiBase;
    public final String defaultModel;

    public AiProvider(String id, String name, String apiBase, String defaultModel) {
        this.id = id;
        this.name = name;
        this.apiBase = apiBase;
        this.defaultModel = defaultModel;
    }

    public static AiProvider custom(String address) {
        if (address == null || address.length() > 2048) return null;
        String value = address.trim();
        java.net.URI uri;
        try {
            uri = new java.net.URI(value);
        } catch (java.net.URISyntaxException error) {
            return null;
        }
        if (uri.getRawAuthority() == null || uri.getRawAuthority().contains("@")
                || uri.getRawQuery() != null || uri.getRawFragment() != null) return null;
        okhttp3.HttpUrl url = okhttp3.HttpUrl.parse(value);
        if (url == null) return null;
        String path = url.encodedPath().replaceFirst("/+$", "");
        if (path.endsWith("/chat/completions")) path = path.substring(0, path.length() - "/chat/completions".length());
        else if (path.endsWith("/models")) path = path.substring(0, path.length() - "/models".length());
        String base = url.newBuilder().encodedPath(path.isEmpty() ? "/" : path).build().toString();
        return new AiProvider(CUSTOM_ID, "自定义 API", base, "");
    }

    public static boolean validApiKey(String key) {
        if (key == null || key.trim().isEmpty()) return false;
        String value = key.trim();
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) <= 32 || value.charAt(i) >= 127) return false;
        }
        return true;
    }
}
