package dev.rootwise.incident.application.port;

/** Performs real changes on managed services. Only called after human approval. */
public interface RemediationExecutor {

    void deploy(String service, String version);

    void restart(String service);

    void setFlag(String service, String flag, boolean enabled);
}
