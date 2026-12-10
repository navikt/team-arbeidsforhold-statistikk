import {BodyShort, Button, ErrorMessage, Heading, Link, Loader, Table, VStack} from "@navikt/ds-react";
import {useEffect, useState} from "react";
import {Link as RouterLink} from "react-router-dom";
import axios from "axios";
import {RepoRulesApi, type RepoRulesOverview} from "../api.ts";
import "./RepoRules.css";

const api = new RepoRulesApi(undefined, undefined, axios.create({baseURL: window.location.origin}));
const tidspunkt = new Intl.DateTimeFormat("nb-NO", {dateStyle: "short", timeStyle: "short"});
const repoPattern = /^[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?\/(?!\.{1,2}$)[A-Za-z0-9._-]+$/;

function formatTime(value?: string) {
    if (!value) return undefined;
    const date = new Date(value);
    return Number.isNaN(date.getTime()) ? undefined : tidspunkt.format(date);
}

function isSafeRepository(repository: string) {
    return repoPattern.test(repository);
}

function repositoryValue(status: RepoRulesOverview["repos"][number]["values"][number]["status"], value?: string) {
    switch (status) {
        case "KNOWN":
            return value ?? "Ukjent";
        case "NOT_COMPARABLE":
            return "Kan ikke sammenlignes";
        case "UNKNOWN":
            return "Ukjent";
    }
}

function rowStatus(status: RepoRulesOverview["repos"][number]["status"]) {
    switch (status) {
        case "READY":
            return "Klar";
        case "PARTIAL":
            return "Delvis";
        case "FAILED":
            return "Feil";
    }
}

function RuleTable({overview}: {overview: RepoRulesOverview}) {
    return (
        <div className="repo-rules__table-scroll" role="region" aria-label="Sammenligning av repo-regler"
             tabIndex={0}>
            <Table size="medium" aria-label="Sammenligning av regler for default branch"
                   className="repo-rules__table">
                <Table.Header>
                    <Table.Row>
                        <Table.ColumnHeader scope="col">Repo</Table.ColumnHeader>
                        <Table.ColumnHeader scope="col">Status</Table.ColumnHeader>
                        {overview.columns.map(column => (
                            <Table.ColumnHeader scope="col" key={column.key}>{column.title}</Table.ColumnHeader>
                        ))}
                    </Table.Row>
                </Table.Header>
                <Table.Body>
                    {overview.repos.map(repository => {
                        const values = new Map(repository.values.map(value => [value.key, value]));
                        return (
                            <Table.Row key={repository.repository}>
                                <Table.HeaderCell scope="row">
                                    {isSafeRepository(repository.repository) ? (
                                        <Link href={`https://github.com/${repository.repository}`}>
                                            {repository.repository}
                                        </Link>
                                    ) : repository.repository}
                                </Table.HeaderCell>
                                <Table.DataCell>{rowStatus(repository.status)}</Table.DataCell>
                                {overview.columns.map(column => {
                                    const value = values.get(column.key);
                                    return (
                                        <Table.DataCell key={column.key}>
                                            {value ? repositoryValue(value.status, value.value) : "Ukjent"}
                                        </Table.DataCell>
                                    );
                                })}
                            </Table.Row>
                        );
                    })}
                </Table.Body>
            </Table>
        </div>
    );
}

export default function RepoRules() {
    const [overview, setOverview] = useState<RepoRulesOverview>();
    const [loading, setLoading] = useState(true);
    const [fetching, setFetching] = useState(false);
    const [requestFailed, setRequestFailed] = useState(false);
    const [retry, setRetry] = useState(0);

    useEffect(() => {
        let active = true;
        let timer: number | undefined;
        const controller = new AbortController();

        async function fetchOverview() {
            setFetching(true);
            setRequestFailed(false);
            try {
                const response = await api.getRepoRules({signal: controller.signal});
                if (!active) return;
                setOverview(response.data);
                if (response.data.status === "PENDING" || response.data.status === "UPDATING") {
                    timer = window.setTimeout(fetchOverview, 3000);
                }
            } catch {
                if (active) setRequestFailed(true);
            } finally {
                if (active) {
                    setFetching(false);
                    setLoading(false);
                }
            }
        }

        void fetchOverview();
        return () => {
            active = false;
            controller.abort();
            if (timer !== undefined) window.clearTimeout(timer);
        };
    }, [retry]);

    const retryRequest = () => {
        setLoading(!overview);
        setRetry(current => current + 1);
    };

    const lastSuccess = formatTime(overview?.lastSuccess);
    const lastAttempt = formatTime(overview?.lastAttempt);
    const polling = overview?.status === "PENDING" || overview?.status === "UPDATING";
    const hasUnresolvedValues = overview?.repos.some(repository =>
        repository.values.some(value => value.status !== "KNOWN")) ?? false;
    const hasSnapshot = overview !== undefined &&
        (overview.lastSuccess !== undefined || overview.repos.length > 0 || overview.columns.length > 0);

    return (
        <VStack as="main" gap="space-24" padding={{xs: "space-16", md: "space-32"}} className="repo-rules">
            <Link as={RouterLink} to="/repoer">Til repooversikten</Link>
            <Heading level="1" size="large">Sammenlign repo-regler</Heading>
            <BodyShort>
                Sammenlign konfigurerte krav for default branch. Tabellen viser bare regler som skiller seg mellom repoene.
            </BodyShort>

            {loading && !overview ? (
                <Loader title="Henter regeloversikten"/>
            ) : requestFailed && !overview ? (
                <VStack gap="space-16" align="start">
                    <ErrorMessage role="alert">Kunne ikke hente regeloversikten. Prøv igjen.</ErrorMessage>
                    <Button variant="secondary" onClick={retryRequest}>Prøv igjen</Button>
                </VStack>
            ) : overview && (
                <>
                    {requestFailed && (
                        <VStack gap="space-8" align="start">
                            <ErrorMessage role="alert">
                                Kunne ikke hente den nyeste sammenligningen. Tabellen viser sist lagrede data.
                            </ErrorMessage>
                            <Button variant="secondary" onClick={retryRequest} disabled={fetching}>Prøv igjen</Button>
                        </VStack>
                    )}
                    {polling && (
                        <Loader title={overview.status === "PENDING" ? "Henter regler fra GitHub" : "Oppdaterer regler fra GitHub"}/>
                    )}
                    {overview.status === "PARTIAL" && (
                        <BodyShort role="status">Noen regler er ukjente eller ikke sammenlignbare.</BodyShort>
                    )}
                    {overview.status === "FAILED" && (
                        <VStack gap="space-8" align="start">
                            <ErrorMessage role="alert">
                                {hasSnapshot ? (
                                    <>
                                        Oppdateringen feilet. Viser sist lagrede data
                                        {lastSuccess && <> fra <time dateTime={overview.lastSuccess}>{lastSuccess}</time></>}.
                                    </>
                                ) : "Kunne ikke hente regeloversikten."}
                            </ErrorMessage>
                            {lastAttempt && (
                                <BodyShort>
                                    Sist forsøkt: <time dateTime={overview.lastAttempt}>{lastAttempt}</time>
                                </BodyShort>
                            )}
                            {!requestFailed && (
                                <Button variant="secondary" onClick={retryRequest} disabled={fetching}>Prøv igjen</Button>
                            )}
                        </VStack>
                    )}
                    {(overview.status === "READY" || overview.status === "PARTIAL" || overview.status === "UPDATING") &&
                        lastSuccess && (
                        <BodyShort role="status">
                            Oppdatert <time dateTime={overview.lastSuccess}>{lastSuccess}</time>
                        </BodyShort>
                    )}

                    {overview.repos.length === 0 && overview.status === "READY" ? (
                        <BodyShort>Ingen ikke-arkiverte repoer funnet.</BodyShort>
                    ) : (
                        <>
                            {overview.columns.length === 0 && !polling &&
                                (overview.status !== "FAILED" || hasSnapshot) && (
                                    <BodyShort>
                                        {hasUnresolvedValues
                                            ? "Ingen forskjeller er funnet blant kjente, sammenlignbare verdier. Sammenligningen er ufullstendig fordi noen verdier er ukjente eller ikke kan sammenlignes."
                                            : "Ingen forskjeller i de sammenlignbare reglene."}
                                    </BodyShort>
                                )}
                            {overview.repos.length > 0 && <RuleTable overview={overview}/>}
                        </>
                    )}
                </>
            )}
        </VStack>
    );
}
