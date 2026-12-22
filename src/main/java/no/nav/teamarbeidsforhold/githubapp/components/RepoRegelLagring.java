package no.nav.teamarbeidsforhold.githubapp.components;

import no.nav.teamarbeidsforhold.githubapp.components.RepoSynkronisering.Repodata;
import no.nav.teamarbeidsforhold.githubapp.entity.Repo;
import no.nav.teamarbeidsforhold.githubapp.entity.RepoRegelInnhenting;
import no.nav.teamarbeidsforhold.githubapp.entity.RepoRegeldata;
import no.nav.teamarbeidsforhold.githubapp.entity.RepoRegelverdi;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRuleValue;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRulesOverview;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRulesRow;
import no.nav.teamarbeidsforhold.githubapp.repository.RepoRegelInnhentingRepository;
import no.nav.teamarbeidsforhold.githubapp.repository.RepoRegeldataRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRulesOverview.StatusEnum.*;

@Component
public final class RepoRegelLagring {
    private static final String INNHENTING_ID = "arbeidsforhold";
    private final RepoRegelInnhentingRepository innhentinger;
    private final RepoRegeldataRepository regeldata;
    private final RepoSynkronisering synkronisering;
    private final RepoRegelTolkning tolkning;
    private final TransactionTemplate skriving;
    private final TransactionTemplate skrivingMedKjørelås;
    private final TransactionTemplate lesing;

    public RepoRegelLagring(final RepoRegelInnhentingRepository innhentinger,
                           final RepoRegeldataRepository regeldata,
                           final RepoSynkronisering synkronisering, final RepoRegelTolkning tolkning,
                           final PlatformTransactionManager transactionManager) {
        this.innhentinger = innhentinger;
        this.regeldata = regeldata;
        this.synkronisering = synkronisering;
        this.tolkning = tolkning;
        this.skriving = new TransactionTemplate(transactionManager);
        this.skriving.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.skrivingMedKjørelås = new TransactionTemplate(transactionManager);
        this.lesing = new TransactionTemplate(transactionManager);
        this.lesing.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.lesing.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.lesing.setReadOnly(true);
    }

    public RepoRulesOverview oversikt() {
        return lesing.execute(_ -> {
            final RepoRegelInnhenting innhenting = innhentinger.findById(INNHENTING_ID).orElse(null);
            final List<RepoRulesRow> rader = regeldata.finnAlleMedVerdier().stream()
                    .filter(data -> data.getRepo().getFullName() != null
                            && !Boolean.TRUE.equals(data.getRepo().getArchived())).map(data ->
                    new RepoRulesRow(data.getRepo().getFullName(), RepoRulesRow.StatusEnum.fromValue(data.getStatus()),
                            data.getValues().entrySet().stream().map(verdi ->
                                    new RepoRuleValue(verdi.getKey(),
                                            RepoRuleValue.StatusEnum.fromValue(verdi.getValue().getStatus()))
                                            .value(verdi.getValue().getValue())).toList())
                            .error(data.getError() == null ? null
                                    : RepoRulesRow.ErrorEnum.fromValue(data.getError()))).toList();
            final RepoRulesOverview resultat = new RepoRulesOverview(
                    innhenting == null ? PENDING : RepoRulesOverview.StatusEnum.fromValue(innhenting.getStatus()),
                    tolkning.ulikeKolonner(rader), rader);
            if (innhenting != null) {
                resultat.setError(innhenting.getError() == null ? null
                        : RepoRulesOverview.ErrorEnum.fromValue(innhenting.getError()));
                resultat.setLastAttempt(innhenting.getLastAttempt() == null ? null
                        : innhenting.getLastAttempt().atOffset(ZoneOffset.UTC));
                resultat.setLastSuccess(innhenting.getLastSuccess() == null ? null
                        : innhenting.getLastSuccess().atOffset(ZoneOffset.UTC));
            }
            return resultat;
        });
    }

    public void lagre(final Instant tidspunkt, final List<Repodata> repoer, final List<RepoRulesRow> rader) {
        lagre(tidspunkt, repoer, rader, skriving);
    }

    public void lagreMedKjørelås(final Instant tidspunkt, final List<Repodata> repoer,
                               final List<RepoRulesRow> rader) {
        lagre(tidspunkt, repoer, rader, skrivingMedKjørelås);
    }

    private void lagre(final Instant tidspunkt, final List<Repodata> repoer, final List<RepoRulesRow> rader,
                       final TransactionTemplate transaksjon) {
        final Set<String> forventede = new HashSet<>();
        for (final Repodata repo : repoer) {
            if (!repo.archived()) {
                forventede.add(repo.fullName());
            }
        }
        final Set<String> mottatte = new HashSet<>();
        for (final RepoRulesRow rad : rader) {
            tolkning.validerRad(rad);
            if (!mottatte.add(rad.getRepository())) {
                throw new IllegalArgumentException("Dupliserte regeldata");
            }
        }
        if (!forventede.equals(mottatte)) {
            throw new IllegalArgumentException("Regeldata samsvarer ikke med teamlisten");
        }
        transaksjon.executeWithoutResult(_ -> {
            final Map<String, Repo> synkroniserte = synkronisering.synkroniser(repoer, tidspunkt);
            final Set<Long> aktiveIder = new HashSet<>();
            for (final String navn : mottatte) {
                aktiveIder.add(synkroniserte.get(navn).getId());
            }
            final Map<Long, RepoRegeldata> eksisterende = new HashMap<>();
            for (final RepoRegeldata data : regeldata.finnAlleMedVerdier()) {
                if (aktiveIder.contains(data.getRepoId())) {
                    eksisterende.put(data.getRepoId(), data);
                } else {
                    regeldata.delete(data);
                }
            }
            final List<RepoRegeldata> nye = new ArrayList<>();
            for (final RepoRulesRow rad : rader) {
                final Repo repo = synkroniserte.get(rad.getRepository());
                final RepoRegeldata data = eksisterende.getOrDefault(repo.getId(), new RepoRegeldata());
                data.setRepoId(repo.getId());
                data.setRepo(repo);
                data.setStatus(rad.getStatus().getValue());
                data.setError(rad.getError() == null ? null : rad.getError().getValue());
                data.getValues().clear();
                for (final RepoRuleValue verdi : rad.getValues()) {
                    final RepoRegelverdi lagret = new RepoRegelverdi();
                    lagret.setStatus(verdi.getStatus().getValue());
                    lagret.setValue(verdi.getValue());
                    data.getValues().put(verdi.getKey(), lagret);
                }
                nye.add(data);
            }
            regeldata.saveAll(nye);
            final RepoRegelInnhenting innhenting = innhenting();
            innhenting.setStatus(rader.stream().allMatch(rad -> rad.getStatus() == RepoRulesRow.StatusEnum.READY)
                    ? READY.getValue() : PARTIAL.getValue());
            innhenting.setError(null);
            innhenting.setLastAttempt(tidspunkt);
            innhenting.setLastSuccess(tidspunkt);
            innhentinger.save(innhenting);
        });
    }

    public void registrerFeil(final Instant tidspunkt, final RepoRulesOverview.ErrorEnum feil) {
        registrerFeil(tidspunkt, feil, skriving);
    }

    public void registrerFeilMedKjørelås(final Instant tidspunkt, final RepoRulesOverview.ErrorEnum feil) {
        registrerFeil(tidspunkt, feil, skrivingMedKjørelås);
    }

    private void registrerFeil(final Instant tidspunkt, final RepoRulesOverview.ErrorEnum feil,
                               final TransactionTemplate transaksjon) {
        transaksjon.executeWithoutResult(_ -> {
            final RepoRegelInnhenting innhenting = innhenting();
            innhenting.setStatus(FAILED.getValue());
            innhenting.setError(feil.getValue());
            innhenting.setLastAttempt(tidspunkt);
            innhentinger.save(innhenting);
        });
    }

    private RepoRegelInnhenting innhenting() {
        return innhentinger.findById(INNHENTING_ID).orElseGet(() -> {
            final RepoRegelInnhenting ny = new RepoRegelInnhenting();
            ny.setId(INNHENTING_ID);
            return ny;
        });
    }
}
