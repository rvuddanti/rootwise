package dev.rootwise.incident.adapters.remediation;

import dev.rootwise.incident.application.port.RemediationExecutor;
import dev.rootwise.incident.config.RootwiseProperties;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Calls the managed services' admin API. Stands in for kubectl / a CD system. */
@Component
public class HttpRemediationExecutor implements RemediationExecutor {

    private final RestClient rest;
    private final RootwiseProperties props;

    public HttpRemediationExecutor(RootwiseProperties props) {
        this.props = props;
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(5));
        this.rest = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public void deploy(String service, String version) {
        post(service, "/admin/deploy", Map.of("version", version));
    }

    @Override
    public void restart(String service) {
        post(service, "/admin/restart", null);
    }

    @Override
    public void setFlag(String service, String flag, boolean enabled) {
        post(service, "/admin/flags/" + flag + "?enabled=" + enabled, null);
    }

    private void post(String service, String path, Object body) {
        var request = rest.post()
                .uri(props.serviceUrlTemplate().formatted(service) + path)
                .header("X-Admin-Token", props.adminToken())
                .contentType(MediaType.APPLICATION_JSON);
        if (body != null) {
            request.body(body);
        }
        request.retrieve().toBodilessEntity();
    }
}
