import {Button, ErrorSummary} from "@navikt/ds-react";
import {
    AdminApi,
    type GithubOppdateringsbestilling,
    GithubOppdateringsbestillingFeilEnum,
    GithubOppdateringsbestillingStatusEnum,
    GithubOppdateringstype,
} from "../api.ts";
import axios from "axios";
import {useEffect, useState} from "react";

const api = new AdminApi(
    undefined,
    undefined,
    axios.create({
        baseURL: window.location.origin,
    })
);

const githubStatus = GithubOppdateringsbestillingStatusEnum;
const githubFeil = GithubOppdateringsbestillingFeilEnum;

const statustekst: Record<GithubOppdateringsbestillingStatusEnum, string> = {
    [githubStatus.Pending]: "Oppdateringen venter på lederpoden.",
    [githubStatus.Running]: "Oppdaterer repoer og reporegler fra GitHub.",
    [githubStatus.Completed]: "Repoer og reporegler er oppdatert.",
    [githubStatus.Partial]: "Repoene er oppdatert, men noen reporegler mangler data.",
    [githubStatus.Failed]: "GitHub-oppdateringen feilet.",
};

const feiltekst: Record<GithubOppdateringsbestillingFeilEnum, string> = {
    [githubFeil.Access]: "GitHub avviste tilgangen.",
    [githubFeil.NotFound]: "GitHub fant ikke dataene.",
    [githubFeil.RateLimit]: "GitHub har begrenset antall forespørsler.",
    [githubFeil.Upstream]: "Tjenesten kunne ikke hente data fra GitHub.",
    [githubFeil.InvalidData]: "GitHub returnerte data tjenesten ikke kan bruke.",
    [githubFeil.Expired]: "Bestillingen ble for gammel til å kjøres.",
    [githubFeil.AttemptsExhausted]: "Jobben ble avbrutt for mange ganger.",
};

function erAktivBestilling(bestilling: GithubOppdateringsbestilling) {
    return bestilling.status === githubStatus.Pending || bestilling.status === githubStatus.Running;
}

export default function AdminPage() {
    const [cveLoading, setCveLoading] = useState(false);
    const [naisLoading, setNaisLoading] = useState(false);
    const [liquibaseLoading, setLiquibaseLoading] = useState(false);
    const [githubLoading, setGithubLoading] = useState(false);
    const [githubBestilling, setGithubBestilling] = useState<GithubOppdateringsbestilling | null>(null);
    const [githubMelding, setGithubMelding] = useState("");
    const aktivGithubId = githubBestilling && erAktivBestilling(githubBestilling) ? githubBestilling.id : null;

    useEffect(() => {
        if (!aktivGithubId) return;

        const avbrudd = new AbortController();
        let tidsur: number | undefined;
        const hentStatus = async () => {
            try {
                const {data} = await api.hentGithubOppdatering(aktivGithubId, {signal: avbrudd.signal, timeout: 10000});
                if (avbrudd.signal.aborted) return;
                setGithubBestilling(data);
                setGithubMelding("");
                if (!erAktivBestilling(data)) return;
            } catch (feil) {
                if (avbrudd.signal.aborted) return;
                const status = axios.isAxiosError(feil) ? feil.response?.status : undefined;
                if (status === 401 || status === 403 || status === 404) {
                    setGithubBestilling(null);
                    setGithubMelding("Du kan ikke lenger se status for denne bestillingen.");
                    return;
                }
                setGithubMelding("Kunne ikke hente status. Siden prøver på nytt.");
            }
            tidsur = window.setTimeout(hentStatus, 4000);
        };
        tidsur = window.setTimeout(hentStatus, 4000);
        return () => {
            avbrudd.abort();
            window.clearTimeout(tidsur);
        };
    }, [aktivGithubId]);

    const handleGithubClick = async () => {
        setGithubLoading(true);
        setGithubBestilling(null);
        setGithubMelding("");
        try {
            const {data} = await api.bestillGithubOppdatering({type: GithubOppdateringstype.Repooversikt}, {timeout: 10000});
            setGithubBestilling(data);
        } catch (feil) {
            const status = axios.isAxiosError(feil) ? feil.response?.status : undefined;
            if (status === 429) {
                setGithubMelding("En oppdatering ble nylig avsluttet. Vent noen minutter før du prøver igjen.");
            } else {
                setGithubMelding("Kunne ikke bekrefte bestillingen. Du kan trykke på knappen igjen.");
            }
        } finally {
            setGithubLoading(false);
        }
    };
    const handleCveClick = async (): Promise<void> => {
        setCveLoading(true);
        await api.apiAdminNvdjobbPost();
        setCveLoading(false);
    }
    const handleNaisClick = async (): Promise<void> => {
        setNaisLoading(true);
        await api.apiAdminNaisjobbPost();
        setNaisLoading(false);
    }
    const handleLiquibaseClick = async (): Promise<void> => {
        setLiquibaseLoading(true);
        await api.apiAdminLiquibaseUnlockPost();
        setLiquibaseLoading(false);
    }

    return (
        <>
            <ErrorSummary heading="Vær grei og ikke trykk på noen av disse knappene hvis du ikke vet nøyaktig hva du gjør.">
                <ErrorSummary.Item>Databasen kan komme i en tilstand hvor appen ikke fungerer.</ErrorSummary.Item>
                <ErrorSummary.Item>Eksterne leverandører kan blokkerer oss for å ha gjort for mange API-kall.</ErrorSummary.Item>
            </ErrorSummary>
            <Button data-color="danger" variant="primary" onClick={handleCveClick} loading={cveLoading}>
                Kjør CVE-jobb
            </Button>
            <Button data-color="danger" variant="primary" onClick={handleNaisClick} loading={naisLoading}>
                Oppdater data fra Nais
            </Button>
            <Button data-color="danger" variant="primary" onClick={handleLiquibaseClick} loading={liquibaseLoading}>
                Nullstill lås på liquibase
            </Button>
            <Button data-color="danger" variant="primary" onClick={handleGithubClick}
                    loading={githubLoading || aktivGithubId !== null}>
                Oppdater repoer fra GitHub
            </Button>
            <p role="status">
                {githubMelding || (githubBestilling && [
                    statustekst[githubBestilling.status],
                    githubBestilling.feil && feiltekst[githubBestilling.feil],
                ].filter(Boolean).join(" "))}
            </p>
        </>
    );
}
