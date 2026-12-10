package com.resolveflow.config;

import io.netty.channel.ChannelOption;
import io.netty.handler.timeout.ReadTimeoutHandler;
import io.netty.handler.timeout.WriteTimeoutHandler;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;

/** 配置调用 Python AI 计算面专用的短连接与 SSE 长流专用 WebClient。 */
@Configuration
public class WebClientConfig {

    @Bean(name = "aiServiceWebClient")
    public WebClient aiServiceWebClient(ResolveFlowProperties properties) {
        int connectTimeoutMs = properties.getAi().getConnectTimeoutMs();
        int readTimeoutMs = properties.getAi().getTriageTimeoutMs();

        HttpClient httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, connectTimeoutMs)
                .responseTimeout(Duration.ofMillis(readTimeoutMs))
                .doOnConnected(conn -> conn
                        .addHandlerLast(new ReadTimeoutHandler(readTimeoutMs, TimeUnit.MILLISECONDS))
                        .addHandlerLast(new WriteTimeoutHandler(connectTimeoutMs, TimeUnit.MILLISECONDS)));

        return WebClient.builder()
                .baseUrl(properties.getAi().getBaseUrl())
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .build();
    }

    @Bean(name = "aiStreamWebClient")
    public WebClient aiStreamWebClient(ResolveFlowProperties properties) {
        int connectTimeoutMs = properties.getAi().getConnectTimeoutMs();
        // SSE 流式诊断持续时间可达数十秒至数分钟，需放宽读超时同时保留短连接超时。
        HttpClient streamClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, connectTimeoutMs)
                .responseTimeout(Duration.ofSeconds(180));

        return WebClient.builder()
                .baseUrl(properties.getAi().getBaseUrl())
                .clientConnector(new ReactorClientHttpConnector(streamClient))
                .build();
    }
}
