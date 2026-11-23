package com.fluxgate.config;

import jakarta.annotation.PreDestroy;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Configuration
@EnableScheduling
@EnableConfigurationProperties(FluxGateProperties.class)
public class AppConfig {

    private ExecutorService executor;
    private HttpClient httpClient;

    @Bean(name = "virtualThreadExecutor")
    public ExecutorService virtualThreadExecutor() {
        if (this.executor == null || this.executor.isShutdown()) {
            this.executor = Executors.newVirtualThreadPerTaskExecutor();
        }
        return this.executor;
    }

    @Bean
    public HttpClient httpClient(FluxGateProperties properties) {
        return httpClient(properties, virtualThreadExecutor());
    }

    public HttpClient httpClient(FluxGateProperties properties, ExecutorService exec) {
        this.executor = exec;
        this.httpClient = HttpClient.newBuilder()
                .executor(exec)
                .connectTimeout(Duration.ofMillis(properties.getProxy().getConnectTimeoutMs()))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        return this.httpClient;
    }

    @PreDestroy
    public void shutdown() {
        if (httpClient != null) {
            try {
                httpClient.close();
            } catch (Exception ignored) {
            }
        }
        if (executor != null) {
            executor.shutdown();
        }
    }
}
