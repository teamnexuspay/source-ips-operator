-- Message IDs this operator issues: an 8-digit sequence (mod 100,000,000) per the Nexus format.
create sequence message_seq;

-- The PSP's own Message ID when this operator reissued it under its BIC (SENT rows), so answers can be mapped back.
alter table message_log add column psp_msg_id varchar(35);
create index message_log_psp_msg_id on message_log (psp_msg_id);

-- Its participants: the PSPs and SAPs that belong to this IPS.
create table participant (
    bic     varchar(11) primary key,
    name    varchar(140) not null,
    role    varchar(3)   not null check (role in ('PSP', 'SAP')),
    lei     varchar(20),
    active  boolean      not null default true
);
insert into participant (bic, name, role) values
    ('SRCPDEFFXXX', 'Source PSP', 'PSP'),
    ('SRCSDEFFXXX', 'Source SAP', 'SAP');

-- Simulated IPS ledger. LIVE for real payments, TEST for X-Test-Mode payments: test money never touches LIVE.
-- A PSP's settlement account is named by its BIC; an FX provider's account at the SAP by its account number.
create table settlement_account (
    book      varchar(4)    not null check (book in ('LIVE', 'TEST')),
    account   varchar(34)   not null,
    owner_bic varchar(11)   not null,
    currency  char(3)       not null,
    balance   numeric(18,2) not null,
    primary key (book, account)
);
insert into settlement_account (book, account, owner_bic, currency, balance) values
    ('LIVE', 'SRCPDEFFXXX', 'SRCPDEFFXXX', 'EUR', 1000000.00),
    ('LIVE', 'FXPEUR0001',  'SRCSDEFFXXX', 'EUR', 0.00),
    ('TEST', 'SRCPDEFFXXX', 'SRCPDEFFXXX', 'EUR', 1000000.00),
    ('TEST', 'FXPEUR0001',  'SRCSDEFFXXX', 'EUR', 0.00);

-- The first leg of each payment: Source PSP -> FX provider's account at the Source SAP.
-- PENDING until pacs.002 ACCC (FINAL) or RJCT/BLCK (REVERSED).
create table settlement_leg (
    uetr                uuid          primary key,
    book                varchar(4)    not null,
    debtor_account      varchar(34)   not null,
    creditor_account    varchar(34)   not null,
    amount              numeric(18,2) not null,
    currency            char(3)       not null,
    status              varchar(8)    not null check (status in ('PENDING', 'FINAL', 'REVERSED')),
    psp_bic             varchar(11)   not null,
    msg_id              varchar(35)   not null,
    reason              varchar(35),
    status_requests     int           not null default 0,
    last_status_request timestamptz,
    created_at          timestamptz   not null default now(),
    updated_at          timestamptz   not null default now()
);
create index settlement_leg_pending on settlement_leg (status, created_at);

create table settlement_entry (
    id               bigint generated always as identity primary key,
    uetr             uuid          not null,
    book             varchar(4)    not null,
    kind             varchar(7)    not null check (kind in ('SETTLE', 'REVERSE')),
    debit_account    varchar(34)   not null,
    credit_account   varchar(34)   not null,
    amount           numeric(18,2) not null,
    currency         char(3)       not null,
    created_at       timestamptz   not null default now()
);

-- admi.004 availability events, sent and received.
create table availability_event (
    id          bigint generated always as identity primary key,
    direction   varchar(8)   not null check (direction in ('SENT', 'RECEIVED')),
    event_code  varchar(4)   not null,
    event_param varchar(70),
    event_desc  varchar(1000),
    event_time  timestamptz  not null,
    created_at  timestamptz  not null default now()
);

-- Daily reconciliation against the camt.054 report.
create table reconciliation_run (
    nexus_day      date         primary key,
    run_at         timestamptz  not null,
    status         varchar(16)  not null,
    report_entries int          not null default 0,
    matched        int          not null default 0,
    detail         varchar(500)
);
create table reconciliation_break (
    nexus_day       date          not null,
    uetr            uuid          not null,
    kind            varchar(16)   not null,
    reported_amount numeric(18,2),
    ledger_amount   numeric(18,2),
    ledger_status   varchar(8),
    primary key (nexus_day, uetr)
);
