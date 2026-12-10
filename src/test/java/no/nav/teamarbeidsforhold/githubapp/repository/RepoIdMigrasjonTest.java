package no.nav.teamarbeidsforhold.githubapp.repository;

import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RepoIdMigrasjonTest {
    private static final String ELDRE_REPO_NAVN = "test/legacy-repo";
    private static final String NYTT_REPO_NAVN = "test/new-repo";
    private static final long NYTT_REPO_ID = 8_000_000_000L;
    private static final Timestamp TEST_TID = Timestamp.valueOf("2026-01-02 03:04:05");

    @Test
    void migrerer_til_github_id_og_tømmer_bare_repoavhengige_data() throws Exception {
        final String databaseNavn = "repo_id_migrasjon_" + UUID.randomUUID().toString().replace("-", "");
        try (final Connection connection =
                     DriverManager.getConnection("jdbc:h2:mem:" + databaseNavn + ";DB_CLOSE_DELAY=-1")) {
            final Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try {
                final ClassLoaderResourceAccessor resourceAccessor =
                        new ClassLoaderResourceAccessor(RepoIdMigrasjonTest.class.getClassLoader());
                final List<String> eldreChangeloger = List.of(
                        "db/changelog/001-create-tables.yaml",
                        "db/changelog/002-lagre-pom-som-xml.yaml",
                        "db/changelog/003-cve-nvd-tabell.yaml",
                        "db/changelog/004-fiks-nvd-ndv-typo.yaml",
                        "db/changelog/005-ny-deployment-lagring.yaml",
                        "db/changelog/006-kritiske-sårbarheter-per-deployment.yaml",
                        "db/changelog/007-støtte-for-slack-meldinger.yaml");
                for (final String changelog : eldreChangeloger) {
                    new Liquibase(changelog, resourceAccessor, database).update(new Contexts(), new LabelExpression());
                }

                seed_eldre_data(connection);

                new Liquibase("db/changelog/008-repo-regler.yaml", resourceAccessor, database)
                        .update(new Contexts(), new LabelExpression());

                assertEquals(0, antall(connection, "repo"));
                assertEquals(0, antall(connection, "pom"));
                assertEquals(0, antall(connection, "workload_repo"));
                assertEquals(1, antall(connection, "workload"));
                assertEquals("test-worker", tekst(connection, "SELECT name FROM workload"));
                assertEquals(1, antall(connection, "deployment"));
                assertEquals("test-worker", tekst(connection, "SELECT workload_name FROM deployment"));
                assertEquals("01", tekst(connection, "SELECT suffix FROM deployment"));
                assertEquals(1, antall(connection, "vulnerability"));
                assertEquals("CVE-TEST-0001", tekst(connection, "SELECT id FROM vulnerability"));
                assertEquals(1, antall(connection, "critical_vulnerability_notice"));
                assertEquals("slack", tekst(connection, "SELECT channel FROM critical_vulnerability_notice"));
                assertEquals("test-worker", tekst(connection, "SELECT who_sent FROM critical_vulnerability_notice"));
                try (final PreparedStatement statement = connection.prepareStatement(
                        "SELECT first_noticed, when_sent FROM critical_vulnerability_notice");
                     final ResultSet historikk = statement.executeQuery()) {
                    assertTrue(historikk.next());
                    assertEquals(TEST_TID, historikk.getTimestamp("first_noticed"));
                    assertEquals(TEST_TID, historikk.getTimestamp("when_sent"));
                }

                assertThrows(SQLException.class, () -> sett_inn(connection,
                        "INSERT INTO repo (id, full_name) VALUES (?, ?)", 0L, "test/zero-id"));
                assertThrows(SQLException.class, () -> sett_inn(connection,
                        "INSERT INTO repo (id, full_name) VALUES (?, ?)", -1L, "test/negative-id"));
                sett_inn(connection,
                        "INSERT INTO repo (id, full_name, clone_url, default_branch, archived) VALUES (?, ?, ?, ?, ?)",
                        NYTT_REPO_ID, NYTT_REPO_NAVN, "https://example.test/new-repo.git", "main", false);
                sett_inn(connection,
                        "INSERT INTO pom (repo_id, path_in_repo, contents) VALUES (?, ?, ?)",
                        NYTT_REPO_ID, "pom.xml", "<project/>");
                sett_inn(connection,
                        "INSERT INTO workload_repo (workload_name, repo_id) VALUES (?, ?)",
                        "test-worker", NYTT_REPO_ID);
                sett_inn(connection,
                        "INSERT INTO repo_rule_data (repo_id, status) VALUES (?, ?)",
                        NYTT_REPO_ID, "READY");
                sett_inn(connection,
                        "INSERT INTO repo_rule_value (repo_id, rule_key, status, rule_value) VALUES (?, ?, ?, ?)",
                        NYTT_REPO_ID, "branch", "KNOWN", "main");

                try (final ResultSet kolonne = connection.getMetaData().getColumns(null, null, "REPO", "ID")) {
                    assertTrue(kolonne.next());
                    assertEquals("BIGINT", kolonne.getString("TYPE_NAME"));
                }
                assertEquals(NYTT_REPO_ID, heltall_lang(
                        connection, "SELECT id FROM repo WHERE full_name = ?", NYTT_REPO_NAVN));
                assertThrows(SQLException.class, () -> sett_inn(connection,
                        "INSERT INTO repo (id, full_name) VALUES (?, ?)", NYTT_REPO_ID, "test/duplicate-id"));
                assertEquals(NYTT_REPO_ID, heltall_lang(connection, "SELECT repo_id FROM pom"));
                assertEquals(NYTT_REPO_ID, heltall_lang(connection, "SELECT repo_id FROM workload_repo"));
                assertEquals(NYTT_REPO_ID, heltall_lang(connection, "SELECT repo_id FROM repo_rule_data"));
                assertEquals(NYTT_REPO_ID, heltall_lang(connection, "SELECT repo_id FROM repo_rule_value"));

                assertThrows(SQLException.class, () -> sett_inn(connection,
                        "INSERT INTO pom (repo_id, path_in_repo) VALUES (?, ?)", 9_000_000_000L, "unknown.xml"));
                assertThrows(SQLException.class, () -> sett_inn(connection,
                        "INSERT INTO workload_repo (workload_name, repo_id) VALUES (?, ?)",
                        "test-worker", 9_000_000_000L));
                assertThrows(SQLException.class, () -> sett_inn(connection,
                        "INSERT INTO repo_rule_data (repo_id, status) VALUES (?, ?)", 9_000_000_000L, "READY"));
                assertThrows(SQLException.class, () -> sett_inn(connection,
                        "DELETE FROM repo WHERE id = ?", NYTT_REPO_ID));
                assertEquals(1, antall(connection, "repo"));
            } finally {
                database.close();
            }
        }
    }

    private static void seed_eldre_data(final Connection connection) throws SQLException {
        sett_inn(connection,
                "INSERT INTO repo (full_name, clone_url, last_seen) VALUES (?, ?, ?)",
                ELDRE_REPO_NAVN, "https://example.test/legacy-repo.git", TEST_TID);
        sett_inn(connection, "INSERT INTO workload (name, workload_type, image) VALUES (?, ?, ?)",
                "test-worker", "app", "example.test/test-worker:1");
        sett_inn(connection,
                "INSERT INTO workload_repo (workload_name, repo_full_name, last_seen) VALUES (?, ?, ?)",
                "test-worker", ELDRE_REPO_NAVN, TEST_TID);
        sett_inn(connection,
                "INSERT INTO pom (repo_full_name, path_in_repo, contents) VALUES (?, ?, ?)",
                ELDRE_REPO_NAVN, "pom.xml", "<project/>");
        sett_inn(connection,
                "INSERT INTO deployment (workload_name, workload_type, environment, suffix) VALUES (?, ?, ?, ?)",
                "test-worker", "app", "prod-gcp", "01");
        sett_inn(connection, "INSERT INTO vulnerability (id) VALUES (?)", "CVE-TEST-0001");
        sett_inn(connection,
                "INSERT INTO critical_vulnerability_notice "
                        + "(vulnerability_id, first_noticed, channel, when_sent, who_sent) VALUES (?, ?, ?, ?, ?)",
                "CVE-TEST-0001", TEST_TID, "slack", TEST_TID, "test-worker");
    }

    private static void sett_inn(final Connection connection, final String sql, final Object... verdier)
            throws SQLException {
        try (final PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int indeks = 0; indeks < verdier.length; indeks++) {
                statement.setObject(indeks + 1, verdier[indeks]);
            }
            statement.executeUpdate();
        }
    }

    private static int antall(final Connection connection, final String sql) throws SQLException {
        try (final PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM " + sql);
             final ResultSet resultat = statement.executeQuery()) {
            resultat.next();
            return resultat.getInt(1);
        }
    }

    private static String tekst(final Connection connection, final String sql) throws SQLException {
        try (final PreparedStatement statement = connection.prepareStatement(sql);
             final ResultSet resultat = statement.executeQuery()) {
            resultat.next();
            return resultat.getString(1);
        }
    }

    private static long heltall_lang(final Connection connection, final String sql, final Object... verdier)
            throws SQLException {
        try (final PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int indeks = 0; indeks < verdier.length; indeks++) {
                statement.setObject(indeks + 1, verdier[indeks]);
            }
            try (final ResultSet resultat = statement.executeQuery()) {
                resultat.next();
                return resultat.getLong(1);
            }
        }
    }
}
