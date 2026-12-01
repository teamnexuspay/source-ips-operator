package com.nexuspay.sourceips.operations;

import com.nexuspay.sourceips.gatewayclient.NexusGatewayClient;
import com.nexuspay.sourceips.iso20022.NexusMessage;
import com.nexuspay.sourceips.iso20022.ValidationResult;
import com.nexuspay.sourceips.iso20022.XsdValidator;
import com.nexuspay.sourceips.journal.MessageJournal;
import com.nexuspay.sourceips.settlement.SettlementLedger;
import com.nexuspay.sourceips.settlement.SettlementLedger.Leg;
import com.nexuspay.sourceips.translation.MessageInfo;
import com.nexuspay.sourceips.translation.XmlDoc;
import java.math.BigDecimal;
import java.net.URI;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Daily reconciliation (README 6.5): the camt.054 report NexusPay publishes for a closed Nexus Day against the first
 * legs in this operator's LIVE book. The manifest comes from {@code GET /v1/camt054?date=YYYYMMDD}; each file is
 * downloaded through its short-lived link (path and query only: the host is always the configured gateway).
 * <ul>
 *   <li>MATCHED: reported BOOK and the leg is FINAL with the same amount and currency (or PDNG and PENDING);</li>
 *   <li>AMOUNT_MISMATCH, STATUS_MISMATCH: both sides have it, but they differ;</li>
 *   <li>NOT_IN_LEDGER: reported, unknown here;</li>
 *   <li>NOT_IN_REPORT: FINAL here that day, not reported.</li>
 * </ul>
 */
@Component
public class Reconciliation {

    private static final Logger log = LoggerFactory.getLogger(Reconciliation.class);
    private static final Pattern URL = Pattern.compile("\"url\"\\s*:\\s*\"([^\"]+)\"");

    public record Break(UUID uetr, String kind, BigDecimal reportedAmount, BigDecimal ledgerAmount, String ledgerStatus) { }

    public record Result(LocalDate nexusDay, String status, int reportEntries, int matched, String detail, List<Break> breaks) { }

    private record Entry(UUID uetr, BigDecimal amount, String currency, String status) { }

    private final NexusGatewayClient nexus;
    private final XsdValidator validator;
    private final SettlementLedger ledger;
    private final MessageJournal journal;
    private final JdbcClient jdbc;
    private final Clock clock;

    public Reconciliation(NexusGatewayClient nexus, XsdValidator validator, SettlementLedger ledger, MessageJournal journal,
                          JdbcClient jdbc, Clock clock) {
        this.nexus = nexus;
        this.validator = validator;
        this.ledger = ledger;
        this.journal = journal;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Yesterday's report, every day (UTC). {@code nexuspay.reconciliation.cron: "-"} turns it off. */
    @Scheduled(cron = "${nexuspay.reconciliation.cron:0 30 1 * * *}", zone = "UTC")
    public void daily() {
        Result r = run(LocalDate.now(clock.withZone(ZoneOffset.UTC)).minusDays(1));
        log.info("Reconciliation {}: {} entries, {} matched, {} breaks ({})", r.nexusDay(), r.reportEntries(), r.matched(), r.breaks().size(), r.status());
    }

    @Transactional
    public Result run(LocalDate day) {
        String date = day.format(DateTimeFormatter.BASIC_ISO_DATE);
        NexusGatewayClient.Response manifest;
        try {
            manifest = nexus.get("/v1/camt054?date=" + date, Map.of());
        } catch (NexusGatewayClient.UnavailableException e) {
            return store(day, "NEXUS_UNAVAILABLE", 0, 0, e.getMessage(), List.of());
        }
        if (!manifest.ok()) {
            return store(day, manifest.status() == 409 ? "NOT_READY" : "FAILED", 0, 0, "manifest: " + manifest.status() + " " + manifest.text(), List.of());
        }
        Map<UUID, Entry> reported = new LinkedHashMap<>();
        Matcher m = URL.matcher(manifest.text());
        while (m.find()) {
            URI link = URI.create(m.group(1).replace("\\u0026", "&").replace("\\/", "/"));
            String pathAndQuery = link.getRawPath() + (link.getRawQuery() == null ? "" : "?" + link.getRawQuery());
            NexusGatewayClient.Response file = nexus.get(pathAndQuery, Map.of("Accept", "application/xml"));
            if (!file.ok()) {
                return store(day, "FAILED", 0, 0, "download " + link.getRawPath() + ": " + file.status(), List.of());
            }
            ValidationResult v = validator.validate(file.body(), NexusMessage.CAMT_054_OUTBOUND);
            if (!v.valid()) {
                return store(day, "FAILED", 0, 0, "camt.054 fails its XSD: " + v.errors().getFirst(), List.of());
            }
            journal.record(MessageJournal.Direction.RECEIVED, MessageInfo.read(NexusMessage.CAMT_054_OUTBOUND, file.body()), null, false, file.body());
            for (var ntry : XmlDoc.parse(file.body()).all("Ntry")) {
                UUID uetr = uuid(XmlDoc.text(ntry, "Refs", "UETR"));
                if (uetr == null) {
                    continue;
                }
                String status = Optional.ofNullable(XmlDoc.text(ntry, "Sts", "Cd")).orElse(XmlDoc.text(ntry, "Sts", "Prtry"));
                var amt = XmlDoc.first(ntry, "Amt").orElse(null); // Ntry/Amt comes first in document order
                if (amt == null) {
                    continue;
                }
                reported.put(uetr, new Entry(uetr, new BigDecimal(amt.getTextContent().trim()), amt.getAttribute("Ccy"), status));
            }
        }
        List<Break> breaks = new ArrayList<>();
        int matched = 0;
        for (Entry e : reported.values()) {
            Optional<Leg> leg = ledger.leg(e.uetr()).filter(l -> l.book() == SettlementLedger.Book.LIVE);
            if (leg.isEmpty()) {
                breaks.add(new Break(e.uetr(), "NOT_IN_LEDGER", e.amount(), null, null));
                continue;
            }
            Leg l = leg.get();
            if (l.amount().compareTo(e.amount()) != 0 || !l.currency().equals(e.currency())) {
                breaks.add(new Break(e.uetr(), "AMOUNT_MISMATCH", e.amount(), l.amount(), l.status()));
            } else if (("BOOK".equals(e.status()) && "FINAL".equals(l.status())) || ("PDNG".equals(e.status()) && "PENDING".equals(l.status()))) {
                matched++;
            } else {
                breaks.add(new Break(e.uetr(), "STATUS_MISMATCH", e.amount(), l.amount(), l.status()));
            }
        }
        var start = day.atStartOfDay(ZoneOffset.UTC).toInstant();
        for (Leg l : ledger.createdBetween(SettlementLedger.Book.LIVE, start, start.plusSeconds(86_400))) {
            if ("FINAL".equals(l.status()) && !reported.containsKey(l.uetr())) {
                breaks.add(new Break(l.uetr(), "NOT_IN_REPORT", null, l.amount(), l.status()));
            }
        }
        return store(day, breaks.isEmpty() ? "RECONCILED" : "BREAKS", reported.size(), matched, null, breaks);
    }

    public Optional<Result> find(LocalDate day) {
        return jdbc.sql("select status, report_entries, matched, detail from reconciliation_run where nexus_day = :d")
                .param("d", day).query((rs, i) -> new Result(day, rs.getString(1), rs.getInt(2), rs.getInt(3), rs.getString(4), breaks(day)))
                .optional();
    }

    private List<Break> breaks(LocalDate day) {
        return jdbc.sql("select uetr, kind, reported_amount, ledger_amount, ledger_status from reconciliation_break where nexus_day = :d order by kind, uetr")
                .param("d", day)
                .query((rs, i) -> new Break(rs.getObject(1, UUID.class), rs.getString(2), rs.getBigDecimal(3), rs.getBigDecimal(4), rs.getString(5)))
                .list();
    }

    private Result store(LocalDate day, String status, int entries, int matched, String detail, List<Break> breaks) {
        String d = detail == null ? null : detail.length() > 500 ? detail.substring(0, 500) : detail;
        jdbc.sql("delete from reconciliation_break where nexus_day = :d").param("d", day).update();
        jdbc.sql("""
                insert into reconciliation_run (nexus_day, run_at, status, report_entries, matched, detail) values (:d, :at, :s, :e, :m, :x)
                on conflict (nexus_day) do update set run_at = :at, status = :s, report_entries = :e, matched = :m, detail = :x""")
                .param("d", day).param("at", Timestamp.from(clock.instant())).param("s", status).param("e", entries)
                .param("m", matched).param("x", new SqlParameterValue(Types.VARCHAR, d)).update();
        for (Break b : breaks) {
            jdbc.sql("insert into reconciliation_break (nexus_day, uetr, kind, reported_amount, ledger_amount, ledger_status) values (:d, :u, :k, :r, :l, :s)")
                    .param("d", day).param("u", new SqlParameterValue(Types.OTHER, b.uetr())).param("k", b.kind())
                    .param("r", new SqlParameterValue(Types.NUMERIC, b.reportedAmount()))
                    .param("l", new SqlParameterValue(Types.NUMERIC, b.ledgerAmount()))
                    .param("s", new SqlParameterValue(Types.VARCHAR, b.ledgerStatus())).update();
        }
        return new Result(day, status, entries, matched, d, breaks);
    }

    private static UUID uuid(String s) {
        try {
            return s == null ? null : UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
