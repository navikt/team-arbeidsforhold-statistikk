package no.nav.teamarbeidsforhold.githubapp.components;

import no.nav.teamarbeidsforhold.githubapp.worker.GithubOppdatering;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GitHub;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static no.nav.teamarbeidsforhold.githubapp.components.GithubOppdateringsKø.Resultat.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GithubOppdateringsKøTest {
    private final LederUtpeker lederUtpeker = mock(LederUtpeker.class);
    private final GitHub api = mock(GitHub.class);
    private final PlatformTransactionManager transaksjoner = mock(PlatformTransactionManager.class);
    private final AtomicReference<Runnable> arbeider = new AtomicReference<>();
    private final GithubBestillinger bestillinger = mock(GithubBestillinger.class);
    private final GithubOppdateringsKø kø = new GithubOppdateringsKø(arbeider::set,
            new TransactionTemplate(transaksjoner), api, lederUtpeker, bestillinger);
    private final GithubOppdatering oppdatering = mock(GithubOppdatering.class);
    private final CountDownLatch fullført = new CountDownLatch(1);

    @Test
    void ikke_leder_avviser_oppdatering_uten_github_kall() {
        assertEquals(IKKE_LEDER, kø.oppdater(oppdatering));

        verifyNoInteractions(api, transaksjoner, oppdatering);
    }

    @Test
    void leder_utfører_kølagt_oppdatering() throws Exception {
        when(lederUtpeker.erLeder()).thenReturn(true);
        when(bestillinger.taKjørelås()).thenReturn(true);
        doAnswer(_ -> {
            fullført.countDown();
            return null;
        }).when(oppdatering).kjør(api);
        assertEquals(KØLAGT, kø.oppdater(oppdatering));

        kjørTilFullført();

        verify(oppdatering).kjør(api);
        verify(oppdatering, never()).avbrutt();
    }

    @Test
    void tapt_lederrolle_avbryter_arbeid_som_allerede_ligger_i_køen() throws Exception {
        when(lederUtpeker.erLeder()).thenReturn(true);
        assertEquals(KØLAGT, kø.oppdater(oppdatering));
        when(lederUtpeker.erLeder()).thenReturn(false);
        signaliserAvbrudd();

        kjørTilFullført();

        verify(oppdatering).avbrutt();
        verify(oppdatering, never()).kjør(any());
        verifyNoInteractions(api, transaksjoner);
    }

    @Test
    void tapt_lederrolle_under_kjøring_varsler_oppdateringen_om_avbrudd() throws Exception {
        when(lederUtpeker.erLeder()).thenReturn(true);
        when(bestillinger.taKjørelås()).thenReturn(true);
        doThrow(new CancellationException("Ikke leder")).when(oppdatering).kjør(api);
        signaliserAvbrudd();
        assertEquals(KØLAGT, kø.oppdater(oppdatering));

        kjørTilFullført();

        verify(oppdatering).avbrutt();
    }

    @Test
    void tapt_lederrolle_etter_siste_github_kall_ruller_tilbake_transaksjonen() throws Exception {
        when(lederUtpeker.erLeder()).thenReturn(true);
        when(bestillinger.taKjørelås()).thenReturn(true);
        doAnswer(_ -> {
            when(lederUtpeker.erLeder()).thenReturn(false);
            return null;
        }).when(oppdatering).kjør(api);
        signaliserAvbrudd();
        assertEquals(KØLAGT, kø.oppdater(oppdatering));

        kjørTilFullført();

        verify(transaksjoner).rollback(any());
        verify(transaksjoner, never()).commit(any());
    }

    @Test
    void opptatt_kjørelås_hindrer_github_kall() throws Exception {
        when(lederUtpeker.erLeder()).thenReturn(true);
        signaliserAvbrudd();
        assertEquals(KØLAGT, kø.oppdater(oppdatering));

        kjørTilFullført();

        verify(oppdatering, never()).kjør(any());
    }

    @Test
    void full_kø_skilles_fra_manglende_lederrolle() {
        when(lederUtpeker.erLeder()).thenReturn(true);
        for (int antall = 0; antall < 100; antall++) {
            assertEquals(KØLAGT, kø.oppdater(oppdatering));
        }

        assertEquals(KØ_FULL, kø.oppdater(oppdatering));
    }

    private void signaliserAvbrudd() {
        doAnswer(_ -> {
            fullført.countDown();
            return null;
        }).when(oppdatering).avbrutt();
    }

    private void kjørTilFullført() throws InterruptedException {
        kø.startTrå();
        final Thread tråd = Thread.ofPlatform().start(arbeider.get());
        try {
            assertTrue(fullført.await(5, TimeUnit.SECONDS));
        } finally {
            tråd.interrupt();
            tråd.join(TimeUnit.SECONDS.toMillis(5));
        }
        assertFalse(tråd.isAlive());
    }
}
