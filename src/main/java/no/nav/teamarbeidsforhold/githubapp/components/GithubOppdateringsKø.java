package no.nav.teamarbeidsforhold.githubapp.components;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import no.nav.teamarbeidsforhold.githubapp.worker.GithubOppdatering;
import org.kohsuke.github.GitHub;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;

@Slf4j
@Component
@Profile("!local")
public class GithubOppdateringsKø {
    private final BlockingQueue<GithubOppdatering> queue = new LinkedBlockingQueue<>(100);
    private final Executor executor;
    private final TransactionTemplate transactionTemplate;
    private final GitHub api;
    private final LederUtpeker lederUtpeker;

    public GithubOppdateringsKø(@Qualifier("github") final Executor executor, final TransactionTemplate transactionTemplate,
                               final GitHub api, final LederUtpeker lederUtpeker) {
        this.executor = executor;
        this.transactionTemplate = transactionTemplate;
        this.api = api;
        this.lederUtpeker = lederUtpeker;
    }

    @PostConstruct
    public void startTrå() {
        executor.execute(this::oppdateringsLoop);
    }

    public enum Resultat {
        KØLAGT, IKKE_LEDER, KØ_FULL
    }

    public Resultat oppdater(final GithubOppdatering oppdatering) {
        if (!lederUtpeker.erLeder()) {
            return Resultat.IKKE_LEDER;
        }
        return queue.offer(oppdatering) ? Resultat.KØLAGT : Resultat.KØ_FULL;
    }

    private void oppdateringsLoop() {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                final GithubOppdatering oppdatering = queue.take();
                if (!lederUtpeker.erLeder()) {
                    log.info("Avbryter kølagt GitHub-oppdatering fordi poden ikke er leder");
                    oppdatering.avbrutt();
                    continue;
                }
                transactionTemplate.<Void>execute(_ -> {
                    try {
                        oppdatering.kjør(api);
                    } catch (final CancellationException _) {
                        log.info("Avbryter GitHub-oppdatering fordi lederrollen er tapt");
                        oppdatering.avbrutt();
                    } catch (final Exception e) {
                        log.info("Oppdatering feilet", e);
                    }
                    return null;
                });
            }
        } catch (final InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }
}