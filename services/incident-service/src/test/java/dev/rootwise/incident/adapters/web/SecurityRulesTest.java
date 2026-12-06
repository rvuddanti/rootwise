package dev.rootwise.incident.adapters.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.rootwise.incident.application.DeploymentService;
import dev.rootwise.incident.application.IncidentQueryService;
import dev.rootwise.incident.application.RemediationService;
import dev.rootwise.incident.application.ReportService;
import java.util.Optional;
import dev.rootwise.incident.config.SecurityConfig;
import dev.rootwise.incident.config.RootwiseProperties;
import dev.rootwise.incident.domain.ProposedRemediation;
import dev.rootwise.incident.domain.RemediationAction;
import dev.rootwise.incident.domain.RemediationProposal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The "zero unapproved write actions" guarantee, as tests: only RESPONDER can approve,
 * and the ai-service identity can read deployment history but never act.
 */
@WebMvcTest(controllers = {IncidentController.class, DeploymentController.class, AuthController.class,
        ReportController.class})
@Import({SecurityConfig.class, SecurityRulesTest.Props.class})
class SecurityRulesTest {

    @TestConfiguration
    @EnableConfigurationProperties(RootwiseProperties.class)
    static class Props {}

    @Autowired MockMvc mvc;
    @MockitoBean IncidentQueryService queries;
    @MockitoBean RemediationService remediation;
    @MockitoBean DeploymentService deployments;
    @MockitoBean SseHub sse;
    @MockitoBean ReportService reports;

    private final UUID incident = UUID.randomUUID();
    private final UUID proposal = UUID.randomUUID();

    private String approveUrl() {
        return "/api/incidents/" + incident + "/proposals/" + proposal + "/approve";
    }

    @Test
    void anonymousIsUnauthorized() throws Exception {
        mvc.perform(get("/api/incidents")).andExpect(status().isUnauthorized());
    }

    @Test
    void viewerCanReadButCannotApprove() throws Exception {
        when(queries.recent()).thenReturn(List.of());
        mvc.perform(get("/api/incidents").with(httpBasic("viewer", "viewer"))).andExpect(status().isOk());
        mvc.perform(post(approveUrl()).with(httpBasic("viewer", "viewer"))).andExpect(status().isForbidden());
        verify(remediation, never()).approve(any(), any(), anyString());
    }

    @Test
    void responderCanApprove() throws Exception {
        when(remediation.approve(incident, proposal, "responder")).thenReturn(RemediationProposal.pending(incident,
                new ProposedRemediation(RemediationAction.RESTART, "inventory", null, "r"), Instant.now()));
        mvc.perform(post(approveUrl()).with(httpBasic("responder", "responder"))).andExpect(status().isOk());
        verify(remediation).approve(incident, proposal, "responder");
    }

    @Test
    void aiServiceCanReadDeploymentsButCannotApproveOrDeploy() throws Exception {
        when(deployments.since(any())).thenReturn(List.of());
        var ai = httpBasic("ai-service", "ai-service-secret");
        mvc.perform(get("/api/deployments").with(ai)).andExpect(status().isOk());
        mvc.perform(post(approveUrl()).with(ai)).andExpect(status().isForbidden());
        mvc.perform(post("/api/deployments").with(ai).contentType("application/json")
                .content("{\"service\":\"payment\",\"version\":\"9.9.9\"}")).andExpect(status().isForbidden());
        mvc.perform(get("/api/incidents").with(ai)).andExpect(status().isForbidden());
        verify(remediation, never()).approve(any(), any(), anyString());
        verify(deployments, never()).deploy(anyString(), anyString(), anyString());
    }

    @Test
    void browserLoginCreatesSessionThatAuthorizesLaterRequests() throws Exception {
        when(queries.recent()).thenReturn(List.of());
        var result = mvc.perform(post("/api/auth/login").contentType("application/json")
                        .content("{\"username\":\"viewer\",\"password\":\"viewer\"}"))
                .andExpect(status().isOk())
                .andReturn();
        var session = (org.springframework.mock.web.MockHttpSession) result.getRequest().getSession(false);
        mvc.perform(get("/api/incidents").session(session)).andExpect(status().isOk());
        mvc.perform(post(approveUrl()).session(session)).andExpect(status().isForbidden());
    }

    @Test
    void browserLoginWithBadPasswordIsUnauthorized() throws Exception {
        mvc.perform(post("/api/auth/login").contentType("application/json")
                .content("{\"username\":\"viewer\",\"password\":\"nope\"}")).andExpect(status().isUnauthorized());
    }

    @Test
    void viewerCanReadReportsButOnlyResponderCanSendTheDigest() throws Exception {
        when(reports.summary(30, false)).thenReturn(new ReportService.Result(null, true));
        when(reports.sendDigest(true)).thenReturn(Optional.of(UUID.randomUUID()));
        mvc.perform(get("/api/reports/summary").with(httpBasic("viewer", "viewer")))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Cache", "HIT"));
        mvc.perform(post("/api/reports/digest").with(httpBasic("viewer", "viewer"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/reports/summary").with(httpBasic("ai-service", "ai-service-secret")))
                .andExpect(status().isForbidden());
        verify(reports, never()).sendDigest(true);
        mvc.perform(post("/api/reports/digest").with(httpBasic("responder", "responder"))).andExpect(status().isAccepted());
        verify(reports).sendDigest(true);
    }

    @Test
    void wrongPasswordIsRejected() throws Exception {
        mvc.perform(post(approveUrl()).with(httpBasic("responder", "guess"))).andExpect(status().isUnauthorized());
    }
}
