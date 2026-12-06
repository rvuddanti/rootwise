package dev.rootwise.demo;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("demo")
public record DemoProperties(String serviceName, String version, String adminToken, String peerUrlTemplate) {

    public String peerUrl(String peer) {
        return peerUrlTemplate.formatted(peer);
    }
}
