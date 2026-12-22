package no.nav.teamarbeidsforhold.githubapp.components;

import lombok.extern.slf4j.Slf4j;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.GithubOppdateringsbestilling;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.GithubOppdateringsbestilling.FeilEnum;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.GithubOppdateringsbestilling.StatusEnum;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.GithubOppdateringstype;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static no.nav.teamarbeidsforhold.githubapp.generert.modell.GithubOppdateringsbestilling.StatusEnum.*;

@Slf4j
@Component
@Profile("!local")
public final class GithubBestillinger {
    public static final Duration MINSTE_PAUSE = Duration.ofMinutes(5);
    private static final Duration MAKS_ALDER = Duration.ofHours(24);
    private static final int MAKS_FORSØK = 3;
    private static final int LÅSENAVNEROM = 2368111;
    private static final String AKTIV_BESTILLING = """
            SELECT * FROM github_oppdateringsbestilling
            WHERE type = ? AND status IN ('PENDING','RUNNING')
            """;
    private static final RowMapper<GithubOppdateringsbestilling> BESTILLING = (rad, _) ->
            new GithubOppdateringsbestilling(rad.getObject("id", UUID.class),
                    GithubOppdateringstype.fromValue(rad.getString("type")),
                    StatusEnum.fromValue(rad.getString("status")),
                    rad.getObject("opprettet", OffsetDateTime.class),
                    rad.getObject("oppdatert", OffsetDateTime.class), rad.getInt("antall_forsøk"))
                    .feil(Optional.ofNullable(rad.getString("feil")).map(FeilEnum::fromValue).orElse(null));

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final TransactionTemplate nyTransaksjon;

    public GithubBestillinger(final JdbcTemplate jdbc, final Clock clock, final PlatformTransactionManager transaksjoner) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.nyTransaksjon = new TransactionTemplate(transaksjoner);
        nyTransaksjon.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        nyTransaksjon.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public boolean taKjørelås() {
        krevTransaksjon();
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT pg_try_advisory_xact_lock(?, ?)", Boolean.class, LÅSENAVNEROM, 1));
    }

    public Optional<GithubOppdateringsbestilling> hent(final UUID id) {
        return jdbc.query("SELECT * FROM github_oppdateringsbestilling WHERE id = ?", BESTILLING, id)
                .stream().findFirst();
    }

    public boolean harAktivBestilling(final GithubOppdateringstype type) {
        return !jdbc.query(AKTIV_BESTILLING, BESTILLING, type.getValue()).isEmpty();
    }

    public Optional<GithubOppdateringsbestilling> bestill(final GithubOppdateringstype type) {
        return Objects.requireNonNull(nyTransaksjon.execute(_ -> {
            // Bestillinger må kunne registreres mens arbeidstråden holder kjørelåsen.
            jdbc.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(?, ?)", Integer.class, LÅSENAVNEROM, 2);
            final Optional<GithubOppdateringsbestilling> aktiv =
                    jdbc.query(AKTIV_BESTILLING, BESTILLING, type.getValue()).stream().findFirst();
            if (aktiv.isPresent()) {
                return aktiv;
            }
            final OffsetDateTime nå = nå();
            if (Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM github_oppdateringsbestilling
                        WHERE type = ? AND oppdatert > ? AND status IN ('COMPLETED','PARTIAL','FAILED'))
                    """, Boolean.class, type.getValue(), nå.minus(MINSTE_PAUSE)))) {
                return Optional.empty();
            }
            final UUID id = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO github_oppdateringsbestilling (id, type, status, opprettet, oppdatert, antall_forsøk)
                    VALUES (?, ?, 'PENDING', ?, ?, 0)
                    """, id, type.getValue(), nå, nå);
            return Optional.of(new GithubOppdateringsbestilling(id, type, PENDING, nå, nå, 0));
        }));
    }

    public Optional<GithubOppdateringsbestilling> startNesteUnderKjørelås(final GithubOppdateringstype type) {
        krevTransaksjon();
        return Objects.requireNonNull(nyTransaksjon.execute(_ -> {
            final Optional<GithubOppdateringsbestilling> aktiv =
                    jdbc.query(AKTIV_BESTILLING, BESTILLING, type.getValue()).stream().findFirst();
            if (aktiv.isEmpty()) {
                return Optional.empty();
            }
            final GithubOppdateringsbestilling bestilling = aktiv.get();
            final OffsetDateTime nå = nå();
            if (!bestilling.getOpprettet().plus(MAKS_ALDER).isAfter(nå)) {
                fullfør(bestilling, FAILED, FeilEnum.EXPIRED);
                return Optional.empty();
            }
            if (bestilling.getAntallForsok() >= MAKS_FORSØK) {
                fullfør(bestilling, FAILED, FeilEnum.ATTEMPTS_EXHAUSTED);
                return Optional.empty();
            }
            final int forsøk = bestilling.getAntallForsok() + 1;
            krevÉnOppdatert(jdbc.update("""
                    UPDATE github_oppdateringsbestilling SET status = 'RUNNING', oppdatert = ?, antall_forsøk = ?
                    WHERE id = ?
                    """, nå, forsøk, bestilling.getId()));
            return Optional.of(bestilling.status(RUNNING).oppdatert(nå).antallForsok(forsøk));
        }));
    }

    public void fullfør(final GithubOppdateringsbestilling bestilling, final StatusEnum status, final FeilEnum feil) {
        krevTransaksjon();
        final OffsetDateTime ferdig = nå();
        krevÉnOppdatert(jdbc.update("""
                UPDATE github_oppdateringsbestilling SET status = ?, oppdatert = ?, feil = ?
                WHERE id = ? AND antall_forsøk = ? AND status IN ('PENDING','RUNNING')
                """, status.getValue(), ferdig, feil == null ? null : feil.getValue(),
                bestilling.getId(), bestilling.getAntallForsok()));
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                log.info("GitHub-bestilling {}: status={}, forsøk={}, varighetMs={}, feil={}",
                        bestilling.getId(), status, bestilling.getAntallForsok(),
                        Duration.between(bestilling.getOppdatert(), ferdig).toMillis(), feil);
            }
        });
    }

    private OffsetDateTime nå() {
        return clock.instant().atOffset(ZoneOffset.UTC);
    }

    private static void krevTransaksjon() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Operasjonen krever en GitHub-køtransaksjon");
        }
    }

    private static void krevÉnOppdatert(final int berørteRader) {
        if (berørteRader != 1) {
            throw new IllegalStateException("GitHub-bestillingens tilstand er endret");
        }
    }
}
