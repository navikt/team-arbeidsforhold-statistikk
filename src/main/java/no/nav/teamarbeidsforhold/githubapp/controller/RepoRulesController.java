package no.nav.teamarbeidsforhold.githubapp.controller;

import no.nav.teamarbeidsforhold.githubapp.components.RepoRegelLagring;
import no.nav.teamarbeidsforhold.githubapp.generert.api.RepoRulesApi;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRulesOverview;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("!local")
public class RepoRulesController implements RepoRulesApi {
    private final RepoRegelLagring lagring;

    public RepoRulesController(final RepoRegelLagring lagring) {
        this.lagring = lagring;
    }

    @Override
    public ResponseEntity<RepoRulesOverview> getRepoRules() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(lagring.oversikt());
    }
}
