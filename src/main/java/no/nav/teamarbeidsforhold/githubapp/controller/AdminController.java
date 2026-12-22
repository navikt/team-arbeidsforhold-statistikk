package no.nav.teamarbeidsforhold.githubapp.controller;

import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.exception.LiquibaseException;
import liquibase.lockservice.LockServiceFactory;
import lombok.extern.slf4j.Slf4j;
import no.nav.teamarbeidsforhold.githubapp.components.GithubBestillinger;
import no.nav.teamarbeidsforhold.githubapp.components.KopierNaisApiData;
import no.nav.teamarbeidsforhold.githubapp.components.KopierNvdCveData;
import no.nav.teamarbeidsforhold.githubapp.generert.api.AdminApi;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.BestillGithubOppdatering;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.GithubOppdateringsbestilling;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestController;

import javax.sql.DataSource;
import java.io.IOException;
import java.net.URI;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;

@RestController
@Slf4j
@Profile("!local")
public class AdminController implements AdminApi {
    private final KopierNvdCveData kopierNvdCveData;
    private final DataSource dataSource;
    private final KopierNaisApiData kopierNaisApiData;
    private final GithubBestillinger githubBestillinger;

    public AdminController(final KopierNvdCveData kopierNvdCveData, final DataSource dataSource,
                           final KopierNaisApiData kopierNaisApiData, final GithubBestillinger githubBestillinger) {
        this.kopierNvdCveData = kopierNvdCveData;
        this.dataSource = dataSource;
        this.kopierNaisApiData = kopierNaisApiData;
        this.githubBestillinger = githubBestillinger;
    }

    @Override
    public ResponseEntity<GithubOppdateringsbestilling> bestillGithubOppdatering(final BestillGithubOppdatering forespørsel) {
        final GithubOppdateringsbestilling bestilling = githubBestillinger.bestill(forespørsel.getType())
                .orElseThrow(() -> {
                    final ErrorResponseException feil = problem(HttpStatus.TOO_MANY_REQUESTS,
                            "En GitHub-oppdatering ble nylig avsluttet. Vent før du prøver igjen.");
                    feil.getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(GithubBestillinger.MINSTE_PAUSE.toSeconds()));
                    return feil;
                });
        return ResponseEntity.accepted()
                .location(URI.create("/api/admin/github-oppdateringer/" + bestilling.getId()))
                .cacheControl(CacheControl.noStore())
                .body(bestilling);
    }

    @Override
    public ResponseEntity<GithubOppdateringsbestilling> hentGithubOppdatering(final UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(githubBestillinger.hent(id)
                .orElseThrow(() -> problem(HttpStatus.NOT_FOUND, "Fant ikke GitHub-bestillingen.")));
    }

    @ExceptionHandler(ErrorResponseException.class)
    public ResponseEntity<ProblemDetail> håndterProblem(final ErrorResponseException feil) {
        return ResponseEntity.status(feil.getStatusCode()).headers(feil.getHeaders()).body(feil.getBody());
    }

    private static ErrorResponseException problem(final HttpStatus status, final String detalj) {
        return new ErrorResponseException(status, ProblemDetail.forStatusAndDetail(status, detalj), null);
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ResponseEntity<Void> apiAdminLiquibaseUnlockPost() {
        try (Connection connection = dataSource.getConnection()) {
            try (PreparedStatement statement = connection.prepareStatement("UPDATE databasechangeloglock SET locked=false WHERE id=1")) {
                if (statement.executeUpdate() != 1) {
                    log.error("Liquibase lås-tabell ble ikke oppdatert, men ga oss ingen feil");
                    return ResponseEntity.internalServerError().build();
                }
            }
        } catch (final SQLException e) {
            log.error("Feil oppstod under forsøk på å låse opp liquibase for ny deploy", e);
            return ResponseEntity.internalServerError().build();
        }
        return ResponseEntity.ok().build();
    }

    @Override
    public ResponseEntity<Void> apiAdminNaisjobbPost() {
        kopierNaisApiData.kopierNaisApiDataTilDatabase().whenComplete((_, feil) -> {
            if (feil != null) {
                log.error("Feil i Nais API oppdatering som ble startet manuelt", feil);
            } else {
                log.info("Data fra Nais API oppdatert");
            }
        });
        return ResponseEntity.accepted().build();
    }

    @Override
    public ResponseEntity<Void> apiAdminNvdjobbPost() {
        try {
            kopierNvdCveData.kopierNvdCveDataTilDatabase().whenComplete((oppdatert, feil) -> {
                if (feil != null) {
                    log.error("Feil i oppdatering som ble startet manuelt", feil);
                } else if (oppdatert) {
                    log.info("CVE data ble oppdatert");
                } else {
                    log.info("CVE data var allerede oppdatert");
                }
            });
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        return ResponseEntity.accepted().build();
    }
}
