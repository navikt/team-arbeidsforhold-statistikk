package no.nav.teamarbeidsforhold.githubapp.githuboppdateringer;

import lombok.extern.slf4j.Slf4j;
import no.nav.teamarbeidsforhold.githubapp.components.RepoSynkronisering;
import no.nav.teamarbeidsforhold.githubapp.components.RepoSynkronisering.Repodata;
import no.nav.teamarbeidsforhold.githubapp.worker.GithubOppdatering;
import org.kohsuke.github.GHRepository;
import org.kohsuke.github.GitHub;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

@Slf4j
@Component
public final class FinnRepoer implements GithubOppdatering {

    private final RepoSynkronisering synkronisering;
    private final TransactionTemplate transaksjon;
    private final Clock clock;

    public FinnRepoer(final RepoSynkronisering synkronisering,
                      final PlatformTransactionManager transactionManager, final Clock clock) {
        this.synkronisering = synkronisering;
        this.transaksjon = new TransactionTemplate(transactionManager);
        this.transaksjon.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    @Override
    public void kjør(final GitHub api) throws IOException {
        log.info("Spør github om repoer");
        final List<Repodata> nye = new ArrayList<>();
        for (final GHRepository repo : api.getOrganization("navikt").getTeamBySlug("arbeidsforhold").listRepositories()) {
            nye.add(Repodata.fraGithub(repo));
        }
        transaksjon.executeWithoutResult(_ -> synkronisering.synkroniser(nye, clock.instant()));
    }
}
