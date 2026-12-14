package no.nav.teamarbeidsforhold.githubapp.components;

import org.kohsuke.github.connector.GitHubConnector;
import org.kohsuke.github.connector.GitHubConnectorRequest;
import org.kohsuke.github.connector.GitHubConnectorResponse;

import java.io.IOException;
import java.util.concurrent.CancellationException;

public final class LederstyrtGithubConnector implements GitHubConnector {
    private final LederUtpeker lederUtpeker;
    private final GitHubConnector transport;

    public LederstyrtGithubConnector(final LederUtpeker lederUtpeker, final GitHubConnector transport) {
        this.lederUtpeker = lederUtpeker;
        this.transport = transport;
    }

    @Override
    public GitHubConnectorResponse send(final GitHubConnectorRequest forespørsel) throws IOException {
        if (!lederUtpeker.erLeder()) {
            throw new CancellationException("GitHub-kall krever bekreftet lederrolle");
        }
        return transport.send(forespørsel);
    }
}
