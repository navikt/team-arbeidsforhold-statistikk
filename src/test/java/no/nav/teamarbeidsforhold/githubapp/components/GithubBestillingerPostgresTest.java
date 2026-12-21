package no.nav.teamarbeidsforhold.githubapp.components;

import liquibase.integration.spring.SpringLiquibase;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.GithubOppdateringsbestilling;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static no.nav.teamarbeidsforhold.githubapp.generert.modell.GithubOppdateringsbestilling.FeilEnum.ATTEMPTS_EXHAUSTED;
import static no.nav.teamarbeidsforhold.githubapp.generert.modell.GithubOppdateringsbestilling.StatusEnum.*;
import static no.nav.teamarbeidsforhold.githubapp.generert.modell.GithubOppdateringstype.REPOOVERSIKT;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "GITHUB_TEST_POSTGRES_URL", matches = "jdbc:postgresql://(localhost|127\\.0\\.0\\.1):\\d+/\\w+")
class GithubBestillingerPostgresTest {
    private static final String SKJEMA = "github_oppdatering_test";
    private static final Clock KLOKKE = Clock.fixed(Instant.parse("2026-12-21T08:00:00Z"), ZoneOffset.UTC);
    private static JdbcTemplate jdbc;
    private static TransactionTemplate transaksjon;
    private static GithubBestillinger bestillinger;

    @BeforeAll
    static void installer_migrasjonen_i_lokal_postgresql() throws Exception {
        final DriverManagerDataSource database = new DriverManagerDataSource(
                System.getenv("GITHUB_TEST_POSTGRES_URL"), System.getenv("GITHUB_TEST_POSTGRES_USER"),
                System.getenv("GITHUB_TEST_POSTGRES_PASSWORD"));
        new JdbcTemplate(database).execute("CREATE SCHEMA IF NOT EXISTS github_oppdatering_test");
        database.setSchema(SKJEMA);
        final SpringLiquibase migrasjon = new SpringLiquibase();
        migrasjon.setDataSource(database);
        migrasjon.setDefaultSchema(SKJEMA);
        migrasjon.setChangeLog("classpath:db/changelog-master.yaml");
        migrasjon.afterPropertiesSet();
        jdbc = new JdbcTemplate(database);
        final DataSourceTransactionManager transaksjoner = new DataSourceTransactionManager(database);
        transaksjon = new TransactionTemplate(transaksjoner);
        bestillinger = new GithubBestillinger(jdbc, KLOKKE, transaksjoner);
    }

    @BeforeEach
    void tøm_bestillinger() {
        jdbc.update("DELETE FROM github_oppdateringsbestilling");
    }

    @Test
    void samtidige_bestillinger_returnerer_samme_id() throws Exception {
        final CountDownLatch start = new CountDownLatch(1);
        try (final ExecutorService arbeidere = Executors.newFixedThreadPool(2)) {
            final Future<UUID> første = arbeidere.submit(() -> bestillEtter(start));
            final Future<UUID> andre = arbeidere.submit(() -> bestillEtter(start));
            start.countDown();
            assertEquals(første.get(5, TimeUnit.SECONDS), andre.get(5, TimeUnit.SECONDS));
        }
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM github_oppdateringsbestilling", Integer.class));
    }

    @Test
    void samme_kjørelås_hindrer_overlapp_og_ny_leder_overtar_en_ufullført_bestilling() {
        final UUID id = bestillinger.bestill(REPOOVERSIKT).orElseThrow().getId();
        transaksjon.executeWithoutResult(gammelLeder -> {
            assertTrue(bestillinger.taKjørelås());
            final GithubOppdateringsbestilling forsøk = bestillinger.startNesteUnderKjørelås(REPOOVERSIKT).orElseThrow();
            bestillinger.fullfør(forsøk, COMPLETED, null);
            final TransactionTemplate annenPod = new TransactionTemplate(transaksjon.getTransactionManager());
            annenPod.setPropagationBehavior(TransactionTemplate.PROPAGATION_REQUIRES_NEW);
            annenPod.executeWithoutResult(_ -> {
                assertFalse(bestillinger.taKjørelås());
                assertEquals(RUNNING, bestillinger.hent(id).orElseThrow().getStatus());
            });
            gammelLeder.setRollbackOnly();
        });

        assertEquals(RUNNING, bestillinger.hent(id).orElseThrow().getStatus());
        transaksjon.executeWithoutResult(_ -> {
            assertTrue(bestillinger.taKjørelås());
            final GithubOppdateringsbestilling forsøk = bestillinger.startNesteUnderKjørelås(REPOOVERSIKT).orElseThrow();
            assertEquals(id, forsøk.getId());
            assertEquals(2, forsøk.getAntallForsok());
            bestillinger.fullfør(forsøk, PARTIAL, null);
        });
        assertEquals(PARTIAL, bestillinger.hent(id).orElseThrow().getStatus());
        assertTrue(bestillinger.bestill(REPOOVERSIKT).isEmpty());
    }

    @Test
    void stopper_etter_tre_avbrutte_forsøk() {
        final UUID id = bestillinger.bestill(REPOOVERSIKT).orElseThrow().getId();
        for (int forsøk = 1; forsøk <= 3; forsøk++) {
            transaksjon.executeWithoutResult(status -> {
                assertTrue(bestillinger.taKjørelås());
                assertTrue(bestillinger.startNesteUnderKjørelås(REPOOVERSIKT).isPresent());
                status.setRollbackOnly();
            });
        }
        transaksjon.executeWithoutResult(_ -> {
            assertTrue(bestillinger.taKjørelås());
            assertTrue(bestillinger.startNesteUnderKjørelås(REPOOVERSIKT).isEmpty());
        });
        assertEquals(FAILED, bestillinger.hent(id).orElseThrow().getStatus());
        assertEquals(ATTEMPTS_EXHAUSTED, bestillinger.hent(id).orElseThrow().getFeil());
    }

    private static UUID bestillEtter(final CountDownLatch start) throws InterruptedException {
        assertTrue(start.await(5, TimeUnit.SECONDS));
        return bestillinger.bestill(REPOOVERSIKT).orElseThrow().getId();
    }
}
