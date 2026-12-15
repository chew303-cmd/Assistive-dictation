package com.assistive.backend.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "assistive.vision")
public class VisionProperties {
    private String baseUrl = "https://open.bigmodel.cn/api/paas/v4";
    private String model = "glm-4.1v-thinking-flash";
    private String apiKey = "";
    private int timeoutSeconds = 90;
    private String mode = "live";

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public int getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public void setTimeoutSeconds(int timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }

    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode;
    }

    public boolean fake() {
        return "fake".equalsIgnoreCase(mode == null ? "" : mode.strip());
    }
}
