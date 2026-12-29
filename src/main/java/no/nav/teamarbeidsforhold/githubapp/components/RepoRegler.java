package no.nav.teamarbeidsforhold.githubapp.components;

import lombok.extern.slf4j.Slf4j;
import no.nav.teamarbeidsforhold.githubapp.components.RepoSynkronisering.Repodata;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.GithubOppdateringsbestilling;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRulesOverview;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRulesRow;
import no.nav.teamarbeidsforhold.githubapp.worker.GithubOppdatering;
import org.kohsuke.github.GHBranch;
import org.kohsuke.github.GHBranchProtection;
import org.kohsuke.github.GHException;
import org.kohsuke.github.GHFileNotFoundException;
import org.kohsuke.github.GHRateLimit;
import org.kohsuke.github.GHRepository;
import org.kohsuke.github.GitHub;
import org.kohsuke.github.HttpException;
import org.kohsuke.github.PagedIterable;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import static no.nav.teamarbeidsforhold.githubapp.components.RepoRegelTolkning.Regelkilde;
import static no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRulesOverview.StatusEnum.*;
import static no.nav.teamarbeidsforhold.githubapp.generert.modell.GithubOppdateringstype.REPOOVERSIKT;

@Slf4j
@Component
public final class RepoRegler implements GithubOppdatering {
    private static final Duration OPPDATERINGSINTERVALL = Duration.ofMinutes(30);
    private static final Duration FEILINTERVALL = Duration.ofMinutes(5);
    private final RepoRegelLagring lagring;
    private final Optional<GithubOppdateringsKø> kø;
    private final Optional<GithubBestillinger> bestillinger;
    private final RepoRegelTolkning tolkning;
    private final Clock clock;
    private final AtomicBoolean oppdateringPågår = new AtomicBoolean();
    private volatile Instant nesteForsøk = Instant.EPOCH;
    private volatile boolean køFull;
    private volatile RepoRulesOverview.ErrorEnum lagringsfeil;

    public RepoRegler(final RepoRegelLagring lagring, final Optional<GithubOppdateringsKø> kø,
                      final Optional<GithubBestillinger> bestillinger, final RepoRegelTolkning tolkning,
                      final Clock clock) {
        this.lagring = lagring;
        this.kø = kø;
        this.bestillinger = bestillinger;
        this.tolkning = tolkning;
        this.clock = clock;
    }

    public void oppdaterVedBehov() {
        final Instant nå = clock.instant();
        final boolean manuell = bestillinger
                .map(lager -> lager.harAktivBestilling(REPOOVERSIKT)).orElse(false);
        if (kø.isPresent() && (manuell || (!nå.isBefore(nesteForsøk) && trengerPeriodiskOppdatering(nå)))
                && oppdateringPågår.compareAndSet(false, true)) {
            nesteForsøk = nå.plus(OPPDATERINGSINTERVALL);
            final GithubOppdateringsKø.Resultat resultat = kø.get().oppdater(this);
            køFull = resultat == GithubOppdateringsKø.Resultat.KØ_FULL;
            if (resultat != GithubOppdateringsKø.Resultat.KØLAGT) {
                oppdateringPågår.set(false);
                nesteForsøk = køFull ? nå.plus(FEILINTERVALL) : Instant.EPOCH;
                if (køFull) {
                    log.warn("Repo-regler: oppdateringskøen er full");
                }
            }
        }
    }

    private boolean trengerPeriodiskOppdatering(final Instant nå) {
        final RepoRulesOverview oversikt = lagring.oversikt();
        return lagringsfeil != null || oversikt.getLastAttempt() == null
                || oversikt.getLastAttempt().toInstant().plus(oversikt.getStatus() == FAILED
                ? FEILINTERVALL : OPPDATERINGSINTERVALL).isBefore(nå);
    }

    public RepoRulesOverview oversikt() {
        final RepoRulesOverview oversikt = lagring.oversikt();
        if (oppdateringPågår.get()) {
            oversikt.setStatus(UPDATING);
        } else if (køFull) {
            oversikt.status(FAILED).error(RepoRulesOverview.ErrorEnum.QUEUE_FULL);
        } else if (lagringsfeil != null) {
            oversikt.status(FAILED).error(lagringsfeil);
        } else if (oversikt.getStatus() == PENDING && kø.isEmpty()) {
            oversikt.status(FAILED).error(RepoRulesOverview.ErrorEnum.UPSTREAM);
        }
        return oversikt;
    }

    @Override
    public void kjør(final GitHub api) {
        try {
            final Optional<GithubOppdateringsbestilling> bestilling =
                    bestillinger.flatMap(lager -> lager.startNesteUnderKjørelås(REPOOVERSIKT));
            if (bestilling.isPresent() || bestillinger.isEmpty() || trengerPeriodiskOppdatering(clock.instant())) {
                oppdater(api, bestilling);
            } else {
                nesteForsøk = Instant.EPOCH;
            }
        } finally {
            oppdateringPågår.set(false);
        }
    }

    private void oppdater(final GitHub api, final Optional<GithubOppdateringsbestilling> bestilling) {
        final Instant forsøk = clock.instant();
        String operasjon = "Oppslag av teamrepoer";
        boolean lagringPåbegynt = false;
        try {
            final List<GHRepository> repoer = avgrensetListe(api.getOrganization("navikt")
                    .getTeamBySlug("arbeidsforhold").listRepositories(), 500).stream()
                    .filter(GHRepository::hasAdminAccess)
                    .toList();
            operasjon = "Tolking av repometadata";
            final List<Repodata> metadata = repoer.stream().map(Repodata::fraGithub).toList();
            operasjon = "Innhenting av reporegler";
            final List<RepoRulesRow> rader = new ArrayList<>();
            for (final GHRepository repo : repoer) {
                if (!repo.isArchived()) {
                    rader.add(hentRegler(api, repo));
                }
            }
            operasjon = "Lagring av regeloversikt";
            lagringPåbegynt = true;
            lagring.lagreMedKjørelås(forsøk, metadata, rader);
            final long komplette = rader.stream().filter(rad -> rad.getStatus() == RepoRulesRow.StatusEnum.READY).count();
            bestilling.ifPresent(jobb -> bestillinger.orElseThrow().fullfør(jobb, komplette == rader.size()
                    ? GithubOppdateringsbestilling.StatusEnum.COMPLETED
                    : GithubOppdateringsbestilling.StatusEnum.PARTIAL, null));
            lagringsfeil = null;
            køFull = false;
            nesteForsøk = forsøk.plus(OPPDATERINGSINTERVALL);
            final long medInnhentingsfeil = rader.stream().filter(rad -> rad.getError() != null).count();
            log.info("Repo-regler: undersøkte {} repoer, {} med komplette data, {} med innhentingsfeil, "
                            + "{} med ufullstendige data uten innhentingsfeil",
                    rader.size(), komplette, medInnhentingsfeil, rader.size() - komplette - medInnhentingsfeil);
        } catch (final CancellationException e) {
            throw e;
        } catch (final IOException | RuntimeException e) {
            final RepoRulesOverview.ErrorEnum feil = RepoRulesOverview.ErrorEnum.fromValue(feilkategori(e));
            nesteForsøk = forsøk.plus(FEILINTERVALL);
            loggFeil(operasjon, null, feil.getValue(), e);
            if (lagringPåbegynt && e instanceof RuntimeException lagringsunntak) {
                lagringsfeil = feil;
                throw lagringsunntak;
            }
            if (bestilling.isPresent()) {
                lagring.registrerFeilMedKjørelås(forsøk, feil);
                bestillinger.orElseThrow().fullfør(bestilling.get(), GithubOppdateringsbestilling.StatusEnum.FAILED,
                        GithubOppdateringsbestilling.FeilEnum.fromValue(feil.getValue()));
                lagringsfeil = null;
            } else {
                try {
                    lagring.registrerFeil(forsøk, feil);
                    lagringsfeil = null;
                } catch (final RuntimeException lagringFeilet) {
                    lagringsfeil = RepoRulesOverview.ErrorEnum.UPSTREAM;
                    log.error("Repo-regler: lagring av feilstatus feilet (kategori UPSTREAM). Feilstatusen er ikke lagret");
                }
            }
        }
    }

    @Override
    public void avbrutt() {
        nesteForsøk = Instant.EPOCH;
        oppdateringPågår.set(false);
    }

    @Override
    public void feilet() {
        nesteForsøk = clock.instant().plus(FEILINTERVALL);
        oppdateringPågår.set(false);
    }

    private RepoRulesRow hentRegler(final GitHub api, final GHRepository repo) {
        final String navn = repo.getFullName();
        if (navn == null || !navn.matches("navikt/[A-Za-z0-9_.-]+")) {
            throw new IllegalArgumentException("Ugyldig teamrepo");
        }
        final String branchNavn = repo.getDefaultBranch();
        Regelkilde classic = Regelkilde.ukjent();
        Regelkilde rulesets = Regelkilde.ukjent();
        RepoRulesRow.ErrorEnum feil = null;
        if (branchNavn == null || branchNavn.isBlank()) {
            log.warn("Repo-regler: hopper over regeloppslag for {}: GitHub oppga ingen standardbranch", navn);
            return tolkning.rad(navn, null, classic, rulesets, RepoRulesRow.ErrorEnum.NOT_FOUND);
        }
        final GHRateLimit rateLimit = api.lastRateLimit();
        if (rateLimit != null && !rateLimit.isExpired() && rateLimit.getRemaining() < 20) {
            log.warn("Repo-regler: hopper over regeloppslag for {}: færre enn 20 GitHub-kall igjen (kategori RATE_LIMIT)", navn);
            return tolkning.rad(navn, branchNavn, classic, rulesets, RepoRulesRow.ErrorEnum.RATE_LIMIT);
        }
        try {
            rulesets = tolkning.rulesets(avgrensetListe(repo.listRulesForBranch(branchNavn), 300));
        } catch (final IOException | GHException | IllegalArgumentException e) {
            feil = registrerOppslagsfeil("Oppslag av ruleset-regler", navn, e);
        }
        String operasjon = "Oppslag av standardbranch";
        try {
            final GHBranch branch = repo.getBranch(branchNavn);
            if (!branch.isProtected()) {
                classic = Regelkilde.ingen();
            } else {
                operasjon = "Oppslag av klassisk branch-beskyttelse";
                final GHBranchProtection protection;
                try {
                    protection = branch.getProtection();
                } catch (final IOException | GHException e) {
                    if ("NOT_FOUND".equals(feilkategori(e))) {
                        return tolkning.rad(navn, branchNavn, Regelkilde.ingen(), rulesets, feil);
                    }
                    throw e;
                }
                Boolean signaturkrav = null;
                try {
                    signaturkrav = protection.getRequiredSignatures();
                } catch (final IOException e) {
                    feil = registrerOppslagsfeil("Oppslag av signaturkrav", navn, e);
                }
                operasjon = "Tolking av klassisk branch-beskyttelse";
                classic = tolkning.classic(protection, signaturkrav);
            }
        } catch (final IOException | GHException | IllegalArgumentException e) {
            feil = registrerOppslagsfeil(operasjon, navn, e);
        }
        return tolkning.rad(navn, branchNavn, classic, rulesets, feil);
    }

    private static <T> List<T> avgrensetListe(final PagedIterable<T> kilde, final int maksAntall) {
        final List<T> resultat = new ArrayList<>();
        for (final T element : kilde.withPageSize(100)) {
            if (resultat.size() == maksAntall) {
                throw new IllegalArgumentException("For mange resultater");
            }
            resultat.add(element);
        }
        return resultat;
    }

    private static RepoRulesRow.ErrorEnum registrerOppslagsfeil(final String operasjon, final String repo,
                                                               final Exception feil) {
        final String kategori = feilkategori(feil);
        loggFeil(operasjon, repo, kategori, feil);
        return RepoRulesRow.ErrorEnum.fromValue(kategori);
    }

    private static void loggFeil(final String operasjon, final String repo, final String kategori, final Exception feil) {
        final Throwable årsak = githubÅrsak(feil);
        final String httpDetalj;
        if (årsak instanceof HttpException httpFeil && httpFeil.getResponseCode() >= 100) {
            httpDetalj = ", HTTP " + httpFeil.getResponseCode();
        } else if (årsak instanceof GHFileNotFoundException) {
            httpDetalj = ", HTTP 404";
        } else {
            httpDetalj = "";
        }
        log.warn("Repo-regler: {} feilet{} (kategori {}{})",
                operasjon, repo == null ? "" : " for " + repo, kategori, httpDetalj);
    }

    private static Throwable githubÅrsak(final Exception feil) {
        return feil instanceof GHException && feil.getCause() != null ? feil.getCause() : feil;
    }

    private static String feilkategori(final Exception feil) {
        final Throwable årsak = githubÅrsak(feil);
        if (årsak instanceof HttpException httpFeil) {
            return switch (httpFeil.getResponseCode()) {
                case 401, 403 -> "ACCESS";
                case 404 -> "NOT_FOUND";
                case 429 -> "RATE_LIMIT";
                default -> "UPSTREAM";
            };
        }
        if (årsak instanceof GHFileNotFoundException) {
            return "NOT_FOUND";
        }
        return årsak instanceof IllegalArgumentException ? "INVALID_DATA" : "UPSTREAM";
    }
}
