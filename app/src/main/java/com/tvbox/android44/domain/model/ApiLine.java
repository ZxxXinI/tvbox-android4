package com.tvbox.android44.domain.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 视频来源线路（MacCMS 接口）。 */
public class ApiLine {
    public final String id;
    public final String name;
    public final String baseUrl;
    private final List<String> baseUrls;
    /** true 表示内置来源（不可删除）；false 表示用户自定义。 */
    public final boolean builtIn;

    public ApiLine(String id, String name, String baseUrl, boolean builtIn) {
        this(id, name, Collections.singletonList(baseUrl), builtIn);
    }

    public ApiLine(String id, String name, List<String> baseUrls, boolean builtIn) {
        this.id = id;
        this.name = name;
        this.baseUrls = Collections.unmodifiableList(new ArrayList<>(baseUrls));
        this.baseUrl = baseUrls.get(0);
        this.builtIn = builtIn;
    }

    public List<String> addresses() {
        // Existing custom interfaces were serialized with a single baseUrl.
        return baseUrls == null || baseUrls.isEmpty() ? Collections.singletonList(baseUrl)
                : Collections.unmodifiableList(baseUrls);
    }

    public String requestKey() {
        StringBuilder key = new StringBuilder(id).append('|');
        for (String address : addresses()) {
            if (address == null) key.append("-1:");
            else key.append(address.length()).append(':').append(address);
        }
        return key.toString();
    }
}
