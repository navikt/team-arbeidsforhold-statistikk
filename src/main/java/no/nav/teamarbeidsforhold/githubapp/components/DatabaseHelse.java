package no.nav.teamarbeidsforhold.githubapp.components;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

@Component("databaseHelse")
public final class DatabaseHelse implements HealthIndicator {
    private final DataSource dataSource;

    public DatabaseHelse(final DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public Health health() {
        try (final Connection forbindelse = dataSource.getConnection()) {
            return forbindelse.isValid(1) ? Health.up().build() : Health.down().build();
        } catch (final SQLException _) {
            return Health.down().build();
        }
    }
}
