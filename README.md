# Source IPS Operator

**Direct participant in the NexusPay Scheme.** Settles the EUR leg from the Source PSP to the FXP's account at the Source SAP (step 3), then hands the instruction to its Gateway (step 4) instead of finishing it locally. Shares its reference data with Nexus.

> The domestic instant payment system in the sending country, connected to the NexusPay gateway: relays setup calls, settles the source leg and forwards payments to NexusPay.

Part of the **NexusPay** proof of concept: a multilateral instant cross-border payment scheme that implements the BIS Innovation Hub **Project Nexus** specification on **Hyperledger Fabric**. Each participant in a Nexus payment is a separate repository.

**Status:** prototype implemented (all functions below, with tests); production security (OAuth2, RFC 9421) not in the prototype · **Owner:** NexusPay Technical Operator · **Contact:** teamnexuspay@gmail.com

---

## 1. Where this repo fits

| Repo | Participant |
|---|---|
| [`nexuspay-gateway`](https://github.com/teamnexuspay/nexuspay-gateway) | NexusPay hub: Drunix ledger platform (a Hyperledger Fabric fork), the `nexuspay` chaincode, the Source and Destination Gateways and the network configuration ([`nexuspay-network/`](https://github.com/teamnexuspay/nexuspay-gateway/tree/main/nexuspay-network)) |
| [`source-psp`](https://github.com/teamnexuspay/source-psp) | Source PSP |
| [`source-ips-operator`](https://github.com/teamnexuspay/source-ips-operator) | Source IPS Operator **← this repo** |
| [`fxp`](https://github.com/teamnexuspay/fxp) | FX Provider (FXP) |
| [`source-sap`](https://github.com/teamnexuspay/source-sap) | Source SAP |
| [`destination-ips-operator`](https://github.com/teamnexuspay/destination-ips-operator) | Destination IPS Operator |
| [`destination-sap`](https://github.com/teamnexuspay/destination-sap) | Destination SAP |
| [`destination-psp`](https://github.com/teamnexuspay/destination-psp) | Destination PSP |

**The 13-step payment** (2024 worked example in the spec: EUR → SGD, €100 debited, rate 1.3774, S$135 credited). NexusPay holds no funds: it coordinates two domestic instant payments (steps 3 and 11), and the chaincode confirms within 60 seconds or reverses.

```mermaid
sequenceDiagram
    participant SP as Source PSP
    participant SI as Source IPS
    participant SS as Source SAP (FXP's EUR a/c)
    participant N as NexusPay gateways (Fabric)
    participant FX as FXP
    participant DI as Destination IPS
    participant DS as Destination SAP (FXP's SGD a/c)
    participant DP as Destination PSP
    Note over SP,DP: Before step 1: reference data, quotes, acmt.023/acmt.024 proxy resolution, Sender confirms
    SP->>SP: 1. Debit Sender €100 (keeps €1.50 fee)
    SP->>SI: 2. pacs.008
    SI->>SS: 3. Settle €98.50: Source PSP → FXP's EUR account
    SS-->>SI: Review for its customer the FXP, accept (spec 11.4.2 steps 5–7)
    SI->>N: 4. Forward pacs.008 to the Source Gateway
    N->>N: 5. Look up quote, apply 1.3774 → S$135.67, transform agents
    N->>DI: 6. Forward pacs.008 to the Destination IPS
    DI->>DS: 7. Send to the Destination SAP for review
    DS-->>DI: 8. FXP has the funds: approve payout
    DI->>DP: 9. pacs.008 for acceptance
    DP-->>DI: 10. Accept
    DI->>DP: 11. Settle S$135.67: FXP's SGD account → Destination PSP
    DP->>DP: 12. Deduct S$0.67 fee, credit Recipient S$135
    DP-->>SP: 13. pacs.002 back via Destination IPS → NexusPay → Source IPS, Sender told
    N-->>FX: Payment notification (callback)
```

## 2. Role

The Source IPS Operator (IPSO) runs the instant payment system the Source PSP and Source SAP belong to. It is one of the two kinds of party that connect **directly** to NexusPay (the other is the FXP). It settles the domestic leg (Source PSP → FXP's account at the Source SAP), translates domestic formats if needed, and exchanges ISO 20022 messages with the gateway.

**How it connects:** **directly** to the NexusPay gateway (Payments and Connectivity API, Operations API), and to its domestic participants (`source-psp`, `source-sap`).

## 3. Responsibilities

1. Relay Payment Setup API calls from its PSPs to NexusPay (or expose an adapted domestic version).
2. Forward `acmt.023` to NexusPay and route `acmt.024` back to the requesting PSP.
3. Receive the PSP's `pacs.008`, validate it, **generate a UETR** if the domestic format lacks one, and translate to the Nexus format if the domestic scheme is not ISO 20022. *(Here the domestic scheme is ISO 20022 already and the Nexus XSD requires the UETR, so the operator only makes the message its own: its Message ID, `AccptncDtTm`, `ClrSys`.)*
4. **Step 3:** settle the source leg immediately: debit the Source PSP and credit the FXP's account at the Source SAP (€98.50 in the example), and have the Source SAP review it for the FXP, watching its response time (4-step model, spec 11.4.2; settlement models in 11.4.5).
5. **Step 4:** hand the `pacs.008` to its NexusPay Gateway instead of finishing it locally; deliver the returned `pacs.002` to the Source PSP and the Source SAP and finalise or reverse the source leg. Never cancel on its own after an uncertain submission: retry, then investigate with `pacs.028` (spec 11.4.4).
6. Send and answer `pacs.028` status requests (the two directions are independent); publish availability with `admi.004`; send `admi.002` for messages it cannot correlate or process.
7. **Share its reference data with Nexus:** participant directory (PSPs and SAPs, BIC/LEI/clearing IDs and their format regex), supported address types and proxies, purpose-code requirements and limits, kept current through onboarding and the Service Desk.
8. Host its own Heartbeat and Health-check endpoints; poll NexusPay's.
9. Retrieve the daily `camt.054` reconciliation report, use the Operational Data Feed, Track and Trace and Service Desk APIs.

## 4. Interfaces

| Direction | Interface | Purpose |
|---|---|---|
| Calls NexusPay | Payment Setup APIs (JSON, read-only) | Countries, address types, FIs, quotes, fees-and-amounts |
| Calls NexusPay | `POST /iso20022/pacs008`, `/pacs002`, `/pacs028`, `/camt029`, `/acmt023`, `/acmt024`, `/admi002`, `/admi004` | Submit ISO 20022 messages (answered with `202 Accepted`) |
| Hosts for NexusPay | Receiving endpoints for `pacs.002`, `acmt.024`, `admi.002`, `admi.004` | Asynchronous replies |
| Calls / hosts | Heartbeat and Health check | Connectivity in both directions |
| Calls NexusPay | Operations API | `camt.054` report, data feed, Track and Trace by UETR, Service Desk |
| Domestic | Connectors to `source-psp` and `source-sap` | Domestic messages and settlement |

**API documentation.** The contract for the PSP-facing and NexusPay-facing APIs is
[`service/src/main/resources/static/openapi.yaml`](service/src/main/resources/static/openapi.yaml): what the service does,
every endpoint, the security and mode rules, the error format, and a sample for each call (the worked example's
EUR 100 → SGD 135 payment; the JSON samples are real responses from the NexusPay gateway's tests). Run the service and open
`/swagger-ui.html`: the contract is the first entry, the code-generated docs the second.

## 5. Data contract

Source of truth: **Nexus Message Specifications** (`2026-10-29-Nexus-Message-Specifications-final.xlsx`, Nexus Message Guidelines, all messages in draft), extracted to [`contracts/`](contracts/): `CONTRACTS.md` (required fields and reject rules per message) and one CSV per message and direction. The guidelines govern **IPSO ↔ Nexus** messages; for this PoC every IPSO also applies them to its own PSPs and SAPs, so all repos share one data model. Status legend (CPMI): **M** mandatory · **RC** recommended · **C** conditional · **O** optional · **N** must not be present (rejected).

| Message (spec sheet) | Direction | What it must do |
|---|---|---|
| `pacs.008` (IPSO to Nexus) | Sends | Forward the PSP's instruction; sets **`GrpHdr/MsgId`** (`YYYYMMDD`+`NXPS081`+seq(8)+**its BIC-11**+`X`), `CreDtTm` (UTC, ms), **`AccptncDtTm`** (starts the SLA clock), `ClrSys/Cd` (its scheme). Generates `UETR` if the PSP could not |
| `pacs.002` (Nexus to IPSO) | Receives | `ACCC` / `BLCK` / `RJCT` (a destination `ACWP` arrives as `ACCC`; `PDNG` is not forwarded); `OrgnlGrpInf` is enriched by Nexus; `InstdAgt` = Source PSP. Finalise or reverse step 3 |
| `acmt.023` (IPSO to Nexus) / `acmt.024` (Nexus to IPSO) | Sends / receives | Relay the PSP's resolution request and the answer |
| `pacs.028` (both) | Sends / receives | Investigation; the two directions are **independent** |
| `camt.054` (Nexus to IPSO) | Receives | Daily reconciliation report (includes `PDNG`; no personal data) |
| `admi.004` (both) | Sends / receives | Availability events: `PIDN` planned downtime notice, `SIDN` start, `UIDN` unplanned start, `EIDN` end, `CIDN` cancel; parameter `EXPECTED_DURATION` |
| `admi.002` (both) | Sends / receives | Technical reject after HTTP 202: `FF01`, `FF02`, `AG09` (correlation failure), `DS28` (processing error); `RltdRef` = rejected Message ID |

Every message it sends is checked against the Nexus XSD and the field rules in `contracts/CONTRACTS.md`; format failures come back as `admi.002 FF02`, business failures as `pacs.002 RJCT` (see the Source PSP list: `DUPL`, `AM02`, `AM09`, `DS04`, `CURR`, `BE19`, `AG02`, `AB06`).

**Schemas and samples for this repo** (in [`contracts/xsd/`](contracts/xsd/) and [`contracts/samples/`](contracts/samples/); check a message with `python contracts/tools/validate.py inbound|outbound file.xml`):

| Schema | Direction | Used for |
|---|---|---|
| [`pacs.008.001.13_Nexus_inbound.xsd`](contracts/xsd/pacs.008.001.13_Nexus_inbound.xsd) · [sample](contracts/samples/pacs.008.001.13_inbound.xml) | IPSO → Nexus | Leg 1 payment instruction |
| [`pacs.002.001.15_Nexus_outbound.xsd`](contracts/xsd/pacs.002.001.15_Nexus_outbound.xsd) · [sample](contracts/samples/pacs.002.001.15_outbound.xml) | Nexus → IPSO | Leg 4 status to the source side / Leg 5 confirmation to the Destination PSP |
| [`acmt.023.001.04_Nexus_inbound.xsd`](contracts/xsd/acmt.023.001.04_Nexus_inbound.xsd) · [sample](contracts/samples/acmt.023.001.04_inbound.xml) | IPSO → Nexus | Proxy resolution / account verification request |
| [`acmt.024.001.04_Nexus_outbound.xsd`](contracts/xsd/acmt.024.001.04_Nexus_outbound.xsd) · [sample](contracts/samples/acmt.024.001.04_outbound.xml) | Nexus → IPSO | Answer (or Nexus-generated negative) to the source side |
| [`pacs.028.001.06_Nexus_inbound.xsd`](contracts/xsd/pacs.028.001.06_Nexus_inbound.xsd) · [sample](contracts/samples/pacs.028.001.06_inbound.xml) | IPSO → Nexus | Source-initiated investigation |
| [`camt.054.001.13_Nexus_outbound.xsd`](contracts/xsd/camt.054.001.13_Nexus_outbound.xsd) · [sample](contracts/samples/camt.054.001.13_outbound.xml) | Nexus → IPSO | Daily reconciliation report |
| [`admi.004.001.02_Nexus_inbound.xsd`](contracts/xsd/admi.004.001.02_Nexus_inbound.xsd) · [sample](contracts/samples/admi.004.001.02_inbound.xml) | IPSO → Nexus | Own downtime: PIDN, SIDN, UIDN, EIDN, CIDN |
| [`admi.004.001.02_Nexus_outbound.xsd`](contracts/xsd/admi.004.001.02_Nexus_outbound.xsd) · [sample](contracts/samples/admi.004.001.02_outbound.xml) | Nexus → IPSO | Downtime broadcast (Nexus or a destination IPS) |
| [`admi.002.001.01_Nexus_inbound.xsd`](contracts/xsd/admi.002.001.01_Nexus_inbound.xsd) · [sample](contracts/samples/admi.002.001.01_inbound.xml) | IPSO → Nexus | Technical reject of a message Nexus delivered |
| [`admi.002.001.01_Nexus_outbound.xsd`](contracts/xsd/admi.002.001.01_Nexus_outbound.xsd) · [sample](contracts/samples/admi.002.001.01_outbound.xml) | Nexus → IPSO | Technical reject of a message it sent |

An XSD failure is refused at the gateway with **HTTP 400**; after **HTTP 202**, rule failures come back as `admi.002` (`FF02`, `AG09`, `DS28`) and business failures as `pacs.002 RJCT` (payments) or a negative `acmt.024` (resolution).

**Rules from the XSDs that matter here:**

- **Message IDs you issue** use **your BIC-11** (or a Nexus-assigned ID) in positions 24-34 and today's or yesterday's UTC date. Nexus rejects reuse of a Message ID or UETR (`DUPL`).
- **acmt.023 checks by Nexus:** the requesting PSP must be registered, active (`AGNT`) and not in downtime (`DS28`); these come back as a negative acmt.024, not as an error code.
- **pacs.002 back from Nexus:** `InstgAgt` = Source Gateway, `InstdAgt` = Source PSP; a destination `ACWP` arrives as `ACCC` and `PDNG` is never forwarded, so wait for the final status or use `pacs.028`.
- **admi.004 you send:** `PIDN` (planned, with `EXPECTED_DURATION=PT<n>H` in whole hours), `SIDN` (planned start, same parameter), `UIDN` (unplanned start), `EIDN` (end), `CIDN` (cancel a planned downtime). `EvtTm` is the expected or actual time, UTC.
- **admi.002 you send** is final: `RltdRef` must be the Message ID Nexus sent you; codes `FF01`, `FF02`, `AG09`, `DS28`. If Nexus cannot match it, it is discarded with an operational alert (no reply).

## 6. Flows to implement

1. **Setup relay:** PSP request → NexusPay → response back, with caching.
2. **Resolution relay:** `acmt.023` out, `acmt.024` back.
3. **Payment:** PSP `pacs.008` (step 2) → validate/translate → settle source leg (step 3) → NexusPay Gateway (step 4) → … → `pacs.002` (step 13) → finalise → PSP.
4. **Exceptions:** RJCT → reverse settlement; timeout → `pacs.028` (Nexus itself cancels expired High-Priority payments with `camt.056` on the destination side); `admi.002` technical rejects.
5. **Operations:** daily reconciliation against `camt.054`, availability via `admi.004`.

## 7. Data it owns

- Domestic settlement accounts of its participants (simulated RTGS/IPS ledger).
- Message journal keyed by UETR and Message ID (unique per sender for 2 months).
- Mapping tables: domestic codes ↔ ISO 20022 External Codes; domestic formats ↔ Nexus format.
- Participant directory (its PSPs and SAPs, with BIC/LEI/clearing IDs).

## 8. Errors, exceptions and timeouts

- Schema failure from NexusPay: `FF01`; missing mandatory element: `CH21` → fix and resend, do not retry blindly.
- `409`: already accepted, still processing → query with `pacs.028`, do not resend.
- `429` → honour `Retry-After`; `502/503/504` → exponential backoff.
- Source leg must be reversible until `pacs.002 ACCC` arrives (or follow the 5-step reservation model).

## 9. On NexusPay (Hyperledger Fabric)

- The Source IPSO is a **Fabric organisation** with its own MSP; its gateway client certificate is issued by the NexusPay CA.
- Each accepted submission becomes a chaincode transaction; the chaincode validates the message, checks the quote on the ledger and starts the 60-second timer.
- Track and Trace reads the same ledger record (by UETR) that the chaincode writes, so status is consistent for all parties.

## Shared rules (apply to every repo)

| Rule | Requirement |
|---|---|
| Message standard | ISO 20022 2025 release: `pacs.008.001.13`, `pacs.002.001.15`, `acmt.023.001.04`, `acmt.024.001.04`, `pacs.028.001.06`, `camt.054.001.13`, `camt.056.001.11`, `camt.029.001.13`, `admi.002.001.01`, `admi.004.001.02` (`pacs.004.001.14` defined for future use only). Validate against the Nexus inbound/outbound XSDs. |
| Message ID | 35 characters: `YYYYMMDD` + `N` + `X` + type (`PS08`, `PS02`, `PS28`, `AC23`, `AC24`, `CA54`, `CA56`, `CA29`) + purpose digit (`1` default / proxy, `2` account verification) + 8-char sender sequence + 11-char sender ID (BIC-11 or Nexus-assigned) + `X`; date today or yesterday (UTC); unique per sender. |
| Payment ID | Every payment carries a **UETR** (UUID v4, RFC 4122), unchanged end to end and repeated in every `pacs.002` and any return. |
| Time | **UTC** in all messages, logs and APIs, millisecond precision `YYYY-MM-DDThh:mm:ss.sssZ`; numeric offsets are rejected. |
| Codes | ISO 20022 External Code Set only, in `<Cd>` (status, reason, proxy type, purpose). `<Prtry>` is rejected. |
| One payment per message | `NbOfTxs` = 1; `ChrgBr` = `DEBT`; two `ChrgsInf` lines (Source PSP fee, Destination PSP fee). |
| Character set | Restricted Latin set (CPMI). Identifiers must not start/end with `/` or contain `//`. |
| Timing | The NexusPay chaincode enforces a **60-second** end-to-end window for a payment. Every hop must respond well inside it. |
| Fees | Fully transparent: debit amount, effective FX rate, Destination PSP deducted fee (computed in advance) and credit amount are known before the Sender confirms. |
| Security (direct connections) | Spec: mTLS with OAuth2 client credentials bound to the certificate, per-API scopes, RFC 9421 message signatures (`rsa-pss-sha512`), `Content-Digest: sha-512`. On NexusPay the client certificate maps to a Fabric MSP identity. **Prototype:** mTLS only (the NexusPay gateway identifies callers by their certificate); OAuth2 and RFC 9421 come later. |
| Async semantics | `202 Accepted` means "received for processing", never "payment succeeded". The business answer arrives later as its own message. An XSD failure is refused with **HTTP 400**. |
| Personal data | Keep it out of logs and reports; operations APIs never return personal data. |

## 10. Technology stack and repository layout

Java 25 service; a direct Fabric participant. The stack is the same in every NexusPay participant repo, so code and people can move between them.

| Area | Choice |
|---|---|
| Language | **Java 25** (LTS); records, sealed types and virtual threads are fine to use. |
| Build | **Gradle 9.4** through the wrapper (`./gradlew`), Kotlin DSL, versions in `gradle/libs.versions.toml`. No Maven. |
| Framework | **Spring Boot 4.1** (Spring Framework 7): web MVC, validation, actuator, JDBC, scheduling. |
| ISO 20022 | The `iso20022` package in the service (see below): Java classes generated from the 17 Nexus XSDs in `contracts/xsd` with JAXB 4, plus XSD validation and the Nexus rules. |
| Calls to NexusPay | JDK `HttpClient` over **mTLS** (a Spring Boot SSL bundle), retrying 429/502/503/504 with backoff. OAuth2 and RFC 9421 signatures: not in the prototype. |
| Fabric | Ledger reads (Track and Trace, the data feed, camt.054) go through the NexusPay gateway's Operations API, which reads the same Fabric record by UETR. The Fabric Gateway client for Java (`fabric-gateway` 1.7.x, gRPC) is on the classpath for direct reads later; the prototype does not use it. |
| Data | PostgreSQL 18 with Flyway migrations. |
| Tests | JUnit 5, Testcontainers (PostgreSQL), and contract tests that replay `contracts/samples`. |
| Local run | Docker Compose (`compose.yaml`). |

**Layout**

```text
source-ips-operator/
├── settings.gradle.kts        # include("service")
├── build.gradle.kts           # plugin versions and group; no code
├── gradle/libs.versions.toml  # one place for versions
├── gradlew, gradlew.bat, gradle/wrapper/
├── compose.yaml               # local PostgreSQL 18 (started by bootRun)
├── Dockerfile, .dockerignore  # container image of the service for the cloud
├── .gitignore, .gitattributes
├── contracts/                 # contract files only (no code)
│   ├── xsd/                   # the 17 Nexus XSDs
│   ├── samples/               # one valid sample message per XSD
│   ├── CONTRACTS.md, csv/, nexus_message_spec.json   # rules from the Nexus Message Specifications
│   └── tools/                 # Python: validate.py, gen_samples.py (no JDK needed)
├── service/                   # Spring Boot 4 application
│   ├── build.gradle.kts
│   ├── src/main/java/com/nexuspay/sourceips/
│   │   ├── SourceIpsOperatorApplication.java
│   │   ├── iso20022/       # Nexus ISO 20022 code (same in every repo): XsdValidator, IsoXml, MessageIds, ExchangeRates, ...
│   │   ├── config/         # XsdValidator, Clock, settings, scheduling
│   │   ├── nexus/          # GET /api/nexus/messages: wiring check
│   │   ├── gatewayclient/  # NexusPay client (mTLS, retries), settings
│   │   ├── endpoints/      # PSP-facing APIs, deliveries from NexusPay, setup relay + cache, heartbeat/health
│   │   ├── journal/        # message_log (dedup, routing), Message ID sequence
│   │   ├── participants/   # directory of this IPS's PSPs and SAPs
│   │   ├── settlement/     # simulated IPS ledger (LIVE and DEMO books), pacs.028 status chasing
│   │   ├── domestic/       # delivery to the PSPs, Source SAP review and notification
│   │   ├── translation/    # making messages the operator's own, messages it writes, field reading
│   │   └── operations/     # /ops: availability (admi.004), Track and Trace, data feed, Service Desk, camt.054 reconciliation
│   ├── src/main/resources/
│   │   ├── application.yaml
│   │   ├── static/openapi.yaml   # the API contract shown on the Swagger page
│   │   └── db/migration/   # V1 message log, V2 routing, V3 settlement, participants, availability, reconciliation
│   └── src/test/java/...       # unit tests, contract tests over contracts/samples, and end-to-end tests against a
│                               # fake NexusPay gateway, PSP and SAP (Testcontainers PostgreSQL)
└── docs/
```

**Build and run**

```bash
./gradlew build              # generates the classes from contracts/xsd, compiles, runs all tests (Docker needed)
./gradlew :service:bootRun   # starts with the mock profile and in-memory H2 on http://localhost:8082
curl -I localhost:8082/       # redirects to Swagger UI
curl localhost:8082/api/nexus/messages   # the 17 Nexus profiles, proves the wiring
```

The `local`, `demo` and `mock` profiles use an in-memory H2 database and do not require PostgreSQL or Docker.
`mock` is the default profile and uses H2, while request behavior is selected independently: `X-Test-Mode: true`
returns local mock responses and suppresses payment settlement and participant delivery; `X-Demo-Mode: true`
enables real downstream calls in demo mode; no mode header enables live downstream calls.
`local` keeps downstream calls mocked for development; `demo` keeps real service calls enabled. Configure
`NEXUS_GATEWAY_URL` and `SOURCE_PSP_URL` for the reachable services.
These profiles keep database state only in memory, so it is cleared when the service stops.
Other profiles use PostgreSQL configured through `DB_URL`, `DB_USERNAME` and `DB_PASSWORD`; `compose.yaml` is available
for optional PostgreSQL testing.

```bash
SPRING_PROFILES_ACTIVE=demo ./gradlew :service:bootRun
```

**Run in the cloud.** For the cloud, the `Dockerfile` builds the service (JDK 25 + Gradle) into a small JRE 25 image that runs as a non-root user; push it to your registry and deploy it on any container platform (Kubernetes, ECS, Azure Container Apps, Cloud Run, ...) with a managed PostgreSQL for the `prod` profile.

```bash
docker build -t source-ips-operator .
docker run -p 8082:8082 -e SPRING_PROFILES_ACTIVE=prod \
  -e DB_URL=jdbc:postgresql://<host>:5432/source_ips_operator \
  -e DB_USERNAME=<user> -e DB_PASSWORD=<secret> source-ips-operator
```

| Setting | Environment variable | Default by profile |
|---|---|---|
| Database | `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` (password from a secret) | In-memory H2 for `local`, `demo` and `mock`; PostgreSQL otherwise |
| HTTP port | `PORT` (set by platforms such as Cloud Run) | `8082` |
| Health probes | liveness `/actuator/health/liveness`, readiness `/actuator/health/readiness` | on |
| mTLS / Fabric identity | mount the client certificate, key and NexusPay CA from a secret and set `spring.ssl.bundle.pem.nexuspay.*` (commented in `application.yaml`) | none |

**Contract files and code.** `contracts/` holds only the contract files. The code that uses them is the `iso20022` package inside the service; the build generates Java classes from `contracts/xsd` and copies the XSDs into the jar. The package gives you:

- generated classes per XSD, e.g. `iso20022.pacs008.inbound.Document`, read and written with `IsoXml.read` / `IsoXml.write` (both validate against the XSD);
- `XsdValidator`: picks the XSD from the message namespace and direction (an invalid inbound message means HTTP 400);
- `MessageIds`, `VerificationIds`, `Uetrs`, `NexusTime`: the 35-character IDs, UUID v4 and UTC millisecond timestamps;
- `ExchangeRates`: exactly 8 decimals for `PreAgrdXchgRate`, and destination amount rounded half-up (EUR 98.50 × 1.37740000 = SGD 135.67);
- `PaymentStatus`: the pacs.002 statuses and how Nexus forwards them (ACWP becomes ACCC; PDNG is not forwarded).

The `contracts/` folder and the `iso20022` package are the same in every participant repo (only the package prefix differs). When the shared rules change, update all of them together.

### Running it
**What is implemented** (each with end-to-end tests):

| Flow (README 6) | How |
|---|---|
| Setup relay | `GET /v1/countries…`, `/fin-insts…`, `/quotes`, `/fees-and-amounts…`, `/fee-formulas…` passed to NexusPay; reference data cached (`max-age` or 300 s, never quotes), `If-None-Match` → 304 |
| Resolution relay | `acmt023` forwarded; `acmt024` back to the PSP, or answered in the same call with `Prefer: wait=n` (≤ 10 s) |
| Payment | member check (403 AG01) → journal (duplicate Message ID → 202, not resent) → **settle leg 1** (LIVE or DEMO book) → **Source SAP review** → operator's Message ID, `AccptncDtTm`, `ClrSys` → NexusPay → `pacs.002`: ACCC final, RJCT/BLCK reversed (not DUPL) → SAP and PSP told |
| Refused before NexusPay | `pacs.002 RJCT` to the PSP: AM04 funds, AC01 account, AM03 currency, the SAP's reason, AB06 SAP silent |
| Exceptions | NexusPay 4xx: leg reversed, PSP may resend; no answer: 503, leg stays pending; no final status after 90 s: `pacs.028` (up to 5, one a minute); unmatched delivery: `admi.002 AG09`; `admi.002` from NexusPay passed to the PSP |
| Operations (`/ops`) | `admi.004` availability both ways (sent from `/ops/availability`, received at `/iso20022/admi004` and passed to the PSPs), participants, settlement book and legs, Track and Trace, data feed, Service Desk, `camt.054` reconciliation (daily 01:30 UTC and on demand) |
| Connectivity | heartbeat (503 when NexusPay is down) and health |

The Swagger page (`/swagger-ui.html`) documents every call with samples.

| Setting | Env var | Default |
|---|---|---|
| `nexuspay.operator-bic` | `OPERATOR_BIC` | `SIPSDEFFXXX` |
| `nexuspay.gateway.base-url` | `NEXUS_GATEWAY_URL` | `http://localhost:8443` |
| `nexuspay.gateway.ssl-bundle` | `NEXUS_SSL_BUNDLE` | empty: plain HTTP, local runs against a fake only |
| `nexuspay.psps.<BIC>` | `SOURCE_PSP_URL` for `SRCPDEFFXXX` | `http://localhost:8081` |
| `nexuspay.source-sap.url` | `SOURCE_SAP_URL` | empty: the operator accepts for the SAP |
| `nexuspay.settlement.*` | | pacs.028 after 90 s, every 60 s, at most 5 |
| `nexuspay.reconciliation.cron` | | `0 30 1 * * *` UTC; `-` turns it off |

**Against the real NexusPay gateway, mutual TLS is needed even in the prototype:** the gateway identifies each caller by its
client certificate's fingerprint (`clientCertSha256` in its config) and delivers answers to the `endpoint` registered there. So:
issue this operator a client certificate, register its fingerprint and this service's base URL in the gateway's config, mount
the certificate, key and gateway CA and set `spring.ssl.bundle.pem.nexuspay.*` (commented in `application.yaml`) with
`NEXUS_SSL_BUNDLE=nexuspay`.

**Modes:** `X-Demo-Mode: true` (a demo session upstream, e.g. source-psp's `demo`/`demo`) is settled in the DEMO book and
passed on to NexusPay and back to the PSP. `X-Test-Mode: true` returns local mock gateway responses, suppresses PSP/SAP
delivery, and accepts inbound pacs.008 messages without settling them. No header means live downstream calls. Both headers
cannot be true together.

**Simulated book:** `SRCPDEFFXXX` (Source PSP, EUR 1,000,000) and `FXPEUR0001` (the FXP's account at the Source SAP) in both
LIVE and DEMO; add accounts and participants with a Flyway migration.

### Build and deploy (AWS)
Same pipeline as `source-psp`, without a UI:
- **GitHub Actions** (`.github/workflows/ci.yml`) on every PR and push to `main` or `release/trunk`: build and test, start the
  service and check health, Swagger, `/openapi.yaml` and `/v3/api-docs`, and validate the contract samples. `security.yml` runs
  CodeQL (Java, Python), dependency review and an OWASP ZAP baseline scan.
- **AWS CodeBuild** (`buildspec.yml`): builds the image, pushes it to ECR `nexuspay/source-ips-operator-backend:<commit>` and
  writes that image into `k8s/source-ips-operator/deployment.yaml`.
- **EKS** (`k8s/source-ips-operator/`): namespace, deployment (port 8082), service, an ExternalSecret reading
  `source-ips-operator/database` (`url`, `username`, `password`) from Secrets Manager, and an ALB ingress for the Swagger page.
  source-psp calls it inside the cluster at `http://source-ips-operator-backend.source-ips-operator:8082`.

## 11. Milestones

1. ✅ Simulated domestic ledger with Source PSP and Source SAP accounts (LIVE and DEMO books).
2. ✅ Gateway client against a mock (mTLS and retries; OAuth2 and RFC 9421 after the prototype).
3. ✅ Setup and acmt relay.
4. ✅ pacs.008 → settlement → Source SAP review → NexusPay → pacs.002 loop.
5. ✅ Exceptions, connectivity checks, availability and daily reconciliation.
6. Next: run against the real NexusPay gateway (mTLS identity registered there), and source-psp's connector to this service.

## 12. Acceptance criteria (definition of done)

- All submissions to NexusPay are validated against the inbound XSD and acknowledged with `202` (signed after the prototype).
- Source-leg settlement is reversed on every RJCT, with no stuck funds; an uncertain submission stays pending and is chased, never cancelled.
- Daily `camt.054` reconciles against the ledger by UETR; any difference is listed as a break (`/ops/reconciliation/{date}`).
- Heartbeat and Health check work in both directions.

## 13. References

- NexusPay: Overview and Technical Specification (project document): https://claude.ai/artifact/K7BPGGMjGQBtAJqWFsUkBd
- Spec sections 11.4 (Payment processing, IPSO role), 11.6 (Messaging and translation), 11.7 (API overview), 11.8 (Payments APIs), 11.9 (Operation APIs)
- Nexus Payments Docs: https://docs.nexusglobalpayments.org
- Message guidelines and XSDs: https://docs.nexusglobalpayments.org/messaging-and-translation/message-guidelines-excel
- Data contract extract: [`contracts/CONTRACTS.md`](contracts/CONTRACTS.md), from `2026-10-29-Nexus-Message-Specifications-final.xlsx`
