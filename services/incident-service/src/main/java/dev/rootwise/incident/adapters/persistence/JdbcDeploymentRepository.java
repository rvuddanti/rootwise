package dev.rootwise.incident.adapters.persistence;

import static dev.rootwise.incident.adapters.persistence.Sql.instant;
import static dev.rootwise.incident.adapters.persistence.Sql.ts;

import dev.rootwise.incident.application.port.DeploymentRepository;
import dev.rootwise.incident.domain.Deployment;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcDeploymentRepository implements DeploymentRepository {

    private final JdbcClient jdbc;

    public JdbcDeploymentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(Deployment d) {
        jdbc.sql("""
                INSERT INTO deployments (service, version, previous_version, deployed_by, deployed_at)
                VALUES (:service, :version, :previous, :by, :at)""")
                .param("service", d.service())
                .param("version", d.version())
                .param("previous", d.previousVersion())
                .param("by", d.deployedBy())
                .param("at", ts(d.deployedAt()))
                .update();
    }

    @Override
    public List<Deployment> since(Instant since) {
        return jdbc.sql("SELECT * FROM deployments WHERE deployed_at >= :since ORDER BY deployed_at")
                .param("since", ts(since))
                .query(this::map)
                .list();
    }

    @Override
    public List<Deployment> history(String service) {
        return jdbc.sql("SELECT * FROM deployments WHERE service = :service ORDER BY deployed_at DESC LIMIT 50")
                .param("service", service)
                .query(this::map)
                .list();
    }

    @Override
    public Optional<String> currentVersion(String service) {
        return jdbc.sql("SELECT version FROM deployments WHERE service = :service ORDER BY deployed_at DESC, id DESC LIMIT 1")
                .param("service", service)
                .query(String.class)
                .optional();
    }

    private Deployment map(ResultSet rs, int row) throws SQLException {
        return new Deployment(
                rs.getLong("id"),
                rs.getString("service"),
                rs.getString("version"),
                rs.getString("previous_version"),
                rs.getString("deployed_by"),
                instant(rs, "deployed_at"));
    }
}
