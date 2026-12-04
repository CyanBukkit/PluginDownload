package com.cyanbukkit.observer.config;

/** Pure Java settings snapshot. API keys are deliberately excluded from toString(). */
public final class ObserverConfig {
    public boolean enabled;
    public boolean consent;
    public String baseUrl = "https://api.openai.com/v1";
    public String model = "gpt-4o-mini";
    public String apiKey = "";
    public boolean persistApiKey;
    public boolean allowLocalhostHttp;
    /** Explicit opt-in: credentials and evidence are sent without transport encryption. */
    public boolean allowHttp;
    public boolean stream = true;
    /** Separate opt-in for readable menu title, item name and Lore in bounded AI evidence. */
    public boolean includeMenuTextForAi;
    public double temperature = 0.2;
    public int timeoutSeconds = 45;
    /** 1 is serial; independent generation tasks otherwise use separate bounded AI requests. */
    public int generationMaxConcurrency = 3;

    public ObserverConfig copy() {
        ObserverConfig copy = new ObserverConfig();
        copy.enabled = enabled;
        copy.consent = consent;
        copy.baseUrl = baseUrl;
        copy.model = model;
        copy.apiKey = apiKey;
        copy.persistApiKey = persistApiKey;
        copy.allowLocalhostHttp = allowLocalhostHttp;
        copy.allowHttp = allowHttp;
        copy.stream = stream;
        copy.includeMenuTextForAi = includeMenuTextForAi;
        copy.temperature = temperature;
        copy.timeoutSeconds = timeoutSeconds;
        copy.generationMaxConcurrency = generationMaxConcurrency;
        return copy;
    }

    public void validate() {
        if (baseUrl == null || baseUrl.isBlank() || baseUrl.length() > 2048)
            throw new IllegalArgumentException("API 地址为空或过长。");
        if (model == null || !model.matches("[A-Za-z0-9._:/-]{1,128}"))
            throw new IllegalArgumentException("模型名称需为 1–128 个字母、数字或 . _ : / -。");
        if (!Double.isFinite(temperature) || temperature < 0 || temperature > 2)
            throw new IllegalArgumentException("温度必须在 0 到 2 之间。");
        if (timeoutSeconds < 5 || timeoutSeconds > 180)
            throw new IllegalArgumentException("超时必须在 5 到 180 秒之间。");
        if (generationMaxConcurrency < 1 || generationMaxConcurrency > 8)
            throw new IllegalArgumentException("子代理最大并发必须在 1 到 8 之间。");
        if (apiKey == null || apiKey.length() > 2048 || apiKey.chars().anyMatch(c -> c < 32 || c > 126))
            throw new IllegalArgumentException("API Key 格式无效（不可包含换行或非 ASCII 字符）。");
    }

    /** An empty UI key uses the environment; the environment value is never persisted. */
    public String resolvedApiKey() {
        return resolvedApiKey(System.getenv("OPENAI_API_KEY"));
    }

    public String resolvedApiKey(String environmentKey) {
        String value = apiKey == null || apiKey.isBlank() ? environmentKey : apiKey;
        if (value == null || value.isBlank() || value.length() > 2048
                || value.chars().anyMatch(c -> c < 33 || c > 126))
            throw new IllegalArgumentException("请填写有效 API Key，或设置 OPENAI_API_KEY 环境变量。");
        return value;
    }

    @Override public String toString() { return "ObserverConfig[apiKey=REDACTED]"; }
}
