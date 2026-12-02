package com.nexuspay.sourceips.operations;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.nexuspay.sourceips.endpoints.ApiException;
import com.nexuspay.sourceips.gatewayclient.NexusGatewayClient;
import com.nexuspay.sourceips.gatewayclient.RequestMode;
import com.nexuspay.sourceips.iso20022.NexusMessage;
import com.nexuspay.sourceips.iso20022.NexusTime;
import com.nexuspay.sourceips.journal.MessageJournal;
import com.nexuspay.sourceips.participants.ParticipantDirectory;
import com.nexuspay.sourceips.settlement.SettlementLedger;
import com.nexuspay.sourceips.translation.MessageBuilder;
import com.nexuspay.sourceips.translation.MessageInfo;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The operator's own console API (README 3.6-3.9): availability (admi.004), the participant directory, the settlement
 * book, Track and Trace, the Operational Data Feed, the Service Desk and camt.054 reconciliation. For the IPS's staff,
 * not its PSPs: in the cloud keep {@code /ops} off the public ingress.
 */
@RestController
@RequestMapping("/ops")
public class OperationsController {

    private static final Set<String> EVENT_CODES = Set.of("PIDN", "SIDN", "UIDN", "EIDN", "CIDN");

    /** Ask to announce this IPS's availability. {@code eventTime} defaults to now (UTC). */
    public record AvailabilityRequest(String eventCode, String eventTime, Integer expectedDurationHours, String description) { }

    /** Track and Trace: NexusPay's view of the payment and this operator's first leg. */
    public record TrackAndTrace(UUID uetr, int nexusStatus, @JsonRawValue String nexus, SettlementLedger.Leg sourceLeg) { }

    private final NexusGatewayClient nexus;
    private final MessageBuilder builder;
    private final MessageJournal journal;
    private final AvailabilityLog availability;
    private final ParticipantDirectory participants;
    private final SettlementLedger ledger;
    private final Reconciliation reconciliation;
    private final Clock clock;

    public OperationsController(NexusGatewayClient nexus, MessageBuilder builder, MessageJournal journal, AvailabilityLog availability,
                                ParticipantDirectory participants, SettlementLedger ledger, Reconciliation reconciliation, Clock clock) {
        this.nexus = nexus;
        this.builder = builder;
        this.journal = journal;
        this.availability = availability;
        this.participants = participants;
        this.ledger = ledger;
        this.reconciliation = reconciliation;
        this.clock = clock;
    }

    /** Announces this IPS's (planned) downtime or its end to NexusPay with admi.004. */
    @PostMapping("/availability")
    public ResponseEntity<Object> announce(@RequestBody AvailabilityRequest request,
                                           @RequestHeader(value = NexusGatewayClient.TEST_MODE, required = false) String testMode,
                                           @RequestHeader(value = NexusGatewayClient.DEMO_MODE, required = false) String demoMode) {
        RequestMode mode = RequestMode.fromHeaders(testMode, demoMode);
        String code = request.eventCode() == null ? "" : request.eventCode().toUpperCase();
        if (!EVENT_CODES.contains(code)) {
            throw bad("eventCode must be one of " + EVENT_CODES);
        }
        boolean planned = code.equals("PIDN") || code.equals("SIDN");
        if (planned && (request.expectedDurationHours() == null || request.expectedDurationHours() < 1)) {
            throw bad("PIDN and SIDN need expectedDurationHours (whole hours, at least 1)");
        }
        Instant when;
        try {
            when = request.eventTime() == null ? clock.instant() : NexusTime.parse(request.eventTime());
        } catch (RuntimeException e) {
            throw bad("eventTime must be UTC with milliseconds, e.g. 2026-11-29T01:00:00.000Z");
        }
        byte[] xml = builder.admi004(code, when, planned ? request.expectedDurationHours() : null, request.description());
        NexusGatewayClient.Response r = nexus.post("/v1/iso20022/admi004", xml, mode);
        if (!r.ok()) {
            return passBack(r);
        }
        MessageInfo info = MessageInfo.read(NexusMessage.ADMI_004_INBOUND, xml);
        journal.recordSent(info, info.msgId(), null, mode.demoMode(), xml);
        availability.record(MessageJournal.Direction.SENT, code, planned ? "EXPECTED_DURATION=PT" + request.expectedDurationHours() + "H" : null,
                request.description(), when);
        return ResponseEntity.accepted().body(Map.of("status", "SENT", "eventCode", code, "eventTime", NexusTime.format(when)));
    }

    @GetMapping("/availability")
    public List<AvailabilityLog.Event> availability() {
        return availability.recent();
    }

    @GetMapping("/participants")
    public List<ParticipantDirectory.Participant> participants() {
        return participants.all();
    }

    @GetMapping("/settlement/accounts")
    public List<SettlementLedger.Account> accounts(@RequestParam(defaultValue = "LIVE") String book) {
        return ledger.accounts(book(book));
    }

    @GetMapping("/settlement/legs/{uetr}")
    public ResponseEntity<SettlementLedger.Leg> leg(@PathVariable String uetr) {
        return ledger.leg(uetr(uetr)).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    /** NexusPay's Track and Trace for the payment, with this operator's first leg beside it. */
    @GetMapping("/track-and-trace/{uetr}")
    public TrackAndTrace trackAndTrace(@PathVariable String uetr,
                                       @RequestHeader(value = NexusGatewayClient.TEST_MODE, required = false) String testMode,
                                       @RequestHeader(value = NexusGatewayClient.DEMO_MODE, required = false) String demoMode) {
        UUID id = uetr(uetr);
        NexusGatewayClient.Response r = nexus.get("/v1/track-and-trace/" + id, modeHeaders(testMode, demoMode));
        boolean json = r.header("content-type").map(c -> c.contains("json")).orElse(false) && r.body().length > 0;
        return new TrackAndTrace(id, r.status(), json ? r.text() : null, ledger.leg(id).orElse(null));
    }

    /** NexusPay's Operational Data Feed (fromDate, toDate, filters, cursor), passed through. */
    @GetMapping("/operational-transactions")
    public ResponseEntity<Object> feed(HttpServletRequest request,
                                       @RequestHeader(value = NexusGatewayClient.TEST_MODE, required = false) String testMode,
                                       @RequestHeader(value = NexusGatewayClient.DEMO_MODE, required = false) String demoMode) {
        String q = request.getQueryString();
        return passBack(nexus.get("/v1/operational-transactions" + (q == null ? "" : "?" + q), modeHeaders(testMode, demoMode)));
    }

    /** A Service Desk request (no customer data), passed to NexusPay with an Idempotency-Key (generated if absent). */
    @PostMapping(path = "/service-requests", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Object> serviceRequest(@RequestBody String body,
                                                 @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                                 @RequestHeader(value = NexusGatewayClient.TEST_MODE, required = false) String testMode,
                                                 @RequestHeader(value = NexusGatewayClient.DEMO_MODE, required = false) String demoMode) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Idempotency-Key", key == null ? UUID.randomUUID().toString() : key);
        headers.putAll(modeHeaders(testMode, demoMode));
        return passBack(nexus.postJson("/v1/service-requests", body.getBytes(StandardCharsets.UTF_8), headers));
    }

    /** Runs the camt.054 reconciliation for a Nexus Day now (it also runs daily for yesterday). */
    @PostMapping("/reconciliation/{date}")
    public Reconciliation.Result reconcile(@PathVariable String date) {
        return reconciliation.run(day(date));
    }

    @GetMapping("/reconciliation/{date}")
    public ResponseEntity<Reconciliation.Result> reconciliation(@PathVariable String date) {
        return reconciliation.find(day(date)).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    private static ResponseEntity<Object> passBack(NexusGatewayClient.Response r) {
        ResponseEntity.BodyBuilder out = ResponseEntity.status(r.status());
        r.headers().forEach(out::header);
        return out.body(r.body());
    }

    private static Map<String, String> modeHeaders(String testMode, String demoMode) {
        RequestMode mode = RequestMode.fromHeaders(testMode, demoMode);
        if (mode.demoMode()) {
            return Map.of(NexusGatewayClient.DEMO_MODE, "true");
        }
        return mode.mockMode() ? Map.of(NexusGatewayClient.TEST_MODE, "true") : Map.of();
    }

    private static SettlementLedger.Book book(String b) {
        try {
            return SettlementLedger.Book.valueOf(b.toUpperCase());
        } catch (IllegalArgumentException e) {
            throw bad("book must be LIVE or DEMO");
        }
    }

    private static UUID uetr(String s) {
        if (s == null || !s.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")) {
            throw bad("uetr must be a lowercase UUID v4");
        }
        return UUID.fromString(s);
    }

    private static LocalDate day(String s) {
        try {
            return LocalDate.parse(s, DateTimeFormatter.BASIC_ISO_DATE);
        } catch (DateTimeParseException e) {
            throw bad("date must be YYYYMMDD");
        }
    }

    private static ApiException bad(String why) {
        return new ApiException(HttpStatus.BAD_REQUEST, "TE001", "INVALID_REQUEST", why);
    }

}
