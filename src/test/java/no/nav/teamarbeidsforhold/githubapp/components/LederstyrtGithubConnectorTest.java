package no.nav.teamarbeidsforhold.githubapp.components;

import org.junit.jupiter.api.Test;
import org.kohsuke.github.GitHub;
import org.kohsuke.github.GitHubBuilder;
import org.kohsuke.github.authorization.AppInstallationAuthorizationProvider;
import org.kohsuke.github.connector.GitHubConnector;
import org.kohsuke.github.connector.GitHubConnectorRequest;
import org.kohsuke.github.connector.GitHubConnectorResponse;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LederstyrtGithubConnectorTest {
    private final LederUtpeker lederUtpeker = mock(LederUtpeker.class);
    private final GitHubConnector transport = mock(GitHubConnector.class);
    private final GitHubConnectorRequest forespørsel = mock(GitHubConnectorRequest.class);
    private final LederstyrtGithubConnector connector = new LederstyrtGithubConnector(lederUtpeker, transport);

    @Test
    void ukjent_lederstatus_blokkerer_github_kall() {
        assertThrows(CancellationException.class, () -> connector.send(forespørsel));

        verifyNoInteractions(transport);
    }

    @Test
    void leder_sender_forespørselen_og_tap_av_lederrollen_stopper_neste_kall() throws IOException {
        final GitHubConnectorResponse respons = mock(GitHubConnectorResponse.class);
        when(transport.send(forespørsel)).thenReturn(respons);
        when(lederUtpeker.erLeder()).thenReturn(true, false);

        assertSame(respons, connector.send(forespørsel));
        assertThrows(CancellationException.class, () -> connector.send(forespørsel));

        verify(transport, times(1)).send(forespørsel);
    }

    @Test
    void github_klienten_bruker_lederkontrollen_også_for_installasjonstokenet() throws IOException {
        when(lederUtpeker.erLeder()).thenReturn(true);
        final List<String> sendte = new ArrayList<>();
        when(transport.send(any())).thenAnswer(kall -> {
            final GitHubConnectorRequest request = kall.getArgument(0);
            sendte.add(request.url().getPath());
            return svar(request);
        });

        assertEquals("navikt", githubMedInstallasjonstoken().getOrganization("navikt").getLogin());

        assertEquals(List.of("/app", "/orgs/navikt/installation",
                "/app/installations/1/access_tokens", "/orgs/navikt"), sendte);
    }

    @Test
    void tapt_lederrolle_stopper_neste_kall_under_henting_av_installasjonstoken() throws IOException {
        when(lederUtpeker.erLeder()).thenReturn(true);
        when(transport.send(any())).thenAnswer(kall -> {
            final GitHubConnectorRequest request = kall.getArgument(0);
            when(lederUtpeker.erLeder()).thenReturn(false);
            return svar(request);
        });

        final GitHub api = githubMedInstallasjonstoken();
        assertThrows(CancellationException.class, () -> api.getOrganization("navikt"));

        verify(transport, times(1)).send(any());
    }

    private GitHub githubMedInstallasjonstoken() throws IOException {
        return new GitHubBuilder().withEndpoint("https://github.invalid")
                .withConnector(connector)
                .withAuthorizationProvider(new AppInstallationAuthorizationProvider(
                        app -> app.getInstallationByOrganization("navikt"), () -> "Bearer test-jwt"))
                .build();
    }

    private GitHubConnectorResponse svar(final GitHubConnectorRequest request) {
        final String json = switch (request.url().getPath()) {
            case "/app" -> "{\"id\":1,\"slug\":\"test\"}";
            case "/orgs/navikt/installation" -> "{\"id\":1}";
            case "/app/installations/1/access_tokens" ->
                    "{\"token\":\"test-token\",\"expires_at\":\"2099-01-01T00:00:00Z\"}";
            case "/orgs/navikt" -> "{\"id\":1,\"login\":\"navikt\"}";
            default -> throw new AssertionError("Uventet GitHub-kall: " + request.url().getPath());
        };
        return new GitHubConnectorResponse(request, 200, Map.of("Content-Type", List.of("application/json"))) {
            @Override
            protected InputStream rawBodyStream() {
                return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
            }
        };
    }
}
