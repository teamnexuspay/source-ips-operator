# Source IPS Operator

**Direct participant in the NexusPay Scheme.** Settles the EUR leg from the Source PSP to the FXP's account at the Source SAP (step 3), then hands the instruction to its Gateway (step 4) instead of finishing it locally. Shares its reference data with Nexus.

> The domestic instant payment system in the sending country, connected to the NexusPay gateway: relays setup calls, settles the source leg and forwards payments to NexusPay.

Part of the **NexusPay** proof of concept: a multilateral instant cross-border payment scheme that implements the BIS Innovation Hub **Project Nexus** specification on **Hyperledger Fabric**. Each participant in a Nexus payment is a separate repository.

**Status:** specification, ready for implementation · **Owner:** NexusPay Technical Operator · **Contact:** teamnexuspay@gmail.com

---

## 1. Where this repo fits

| Repo | Participant |
|---|---|
| `nexuspay-network` (repo 1, link to be added) | NexusPay gateway, Fabric network and chaincode |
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
3. Receive the PSP's `pacs.008`, validate it, **generate a UETR** if the domestic format lacks one, and translate to the Nexus format if the domestic scheme is not ISO 20022.
4. **Step 3:** settle the source leg immediately: debit the Source PSP and credit the FXP's account at the Source SAP (€98.50 in the example), or reserve per the 4-step / 5-step model in spec 11.4.5.
5. **Step 4:** hand the `pacs.008` to its NexusPay Gateway instead of finishing it locally; deliver the returned `pacs.002` to the Source PSP and finalise or reverse the source leg.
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
| Security (direct connections) | mTLS with OAuth2 client credentials bound to the certificate, per-API scopes, RFC 9421 message signatures (`rsa-pss-sha512`), `Content-Digest: sha-512`. On NexusPay the client certificate maps to a Fabric MSP identity. |
| Async semantics | `202 Accepted` means "received for processing", never "payment succeeded". The business answer arrives later as its own message. An XSD failure is refused with **HTTP 400**. |
| Personal data | Keep it out of logs and reports; operations APIs never return personal data. |

## 10. Suggested repository layout

```text
source-ips-operator/
├── gateway-client/  # mTLS + OAuth2 + RFC 9421 client for the NexusPay gateway
├── endpoints/       # hosted receiving endpoints + heartbeat/health
├── settlement/      # simulated domestic IPS ledger (PSP and SAP accounts)
├── translation/     # domestic <-> ISO 20022 mapping, code tables
├── iso20022/        # builders, parsers, XSD validation
├── operations/      # camt.054 reconciliation, data feed, track and trace
├── test/
└── docs/
```

Language is not fixed yet (Go or Node.js/TypeScript both fit Fabric well). Keep ISO 20022 handling behind one `iso20022/` module so XSD validation and message building are shared and testable.

## 11. Milestones

1. Simulated domestic ledger with Source PSP and Source SAP accounts.
2. Gateway client with full security stack against a mock.
3. Setup and acmt relay.
4. pacs.008 → settlement → NexusPay → pacs.002 loop.
5. Exceptions, connectivity checks and daily reconciliation.

## 12. Acceptance criteria (definition of done)

- All submissions to NexusPay are signed, validated against the inbound XSD and acknowledged with `202`.
- Source-leg settlement is reversed on every RJCT, with no stuck funds.
- Daily `camt.054` reconciles to zero differences against its journal.
- Heartbeat and Health check work in both directions.

## 13. References

- NexusPay: Overview and Technical Specification (project document): https://claude.ai/artifact/K7BPGGMjGQBtAJqWFsUkBd
- Spec sections 11.4 (Payment processing, IPSO role), 11.6 (Messaging and translation), 11.7 (API overview), 11.8 (Payments APIs), 11.9 (Operation APIs)
- Nexus Payments Docs: https://docs.nexusglobalpayments.org
- Message guidelines and XSDs: https://docs.nexusglobalpayments.org/messaging-and-translation/message-guidelines-excel
- Data contract extract: [`contracts/CONTRACTS.md`](contracts/CONTRACTS.md), from `2026-10-29-Nexus-Message-Specifications-final.xlsx`
