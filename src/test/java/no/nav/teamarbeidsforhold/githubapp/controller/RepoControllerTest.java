package no.nav.teamarbeidsforhold.githubapp.controller;

import no.nav.teamarbeidsforhold.githubapp.components.Lagring;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.Repo;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.*;

class RepoControllerTest {
    @Test
    void returnerer_repoer_fra_databasen_uten_å_starte_oppdatering() {
        final Lagring lagring = mock(Lagring.class);
        final List<Repo> repoer = List.of(
                new Repo("navikt/test", URI.create("https://github.com/navikt/test.git"), 0, 0));
        when(lagring.alleRepoer()).thenReturn(repoer);
        final RepoController controller = new RepoController(lagring);

        assertSame(repoer, controller.apiRepoGet().getBody());

        verify(lagring).alleRepoer();
        verifyNoMoreInteractions(lagring);
    }
}
