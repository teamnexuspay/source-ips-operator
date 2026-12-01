create table message_log (
    id            bigint generated always as identity primary key,
    direction     varchar(8)   not null check (direction in ('SENT', 'RECEIVED')),
    message_name  varchar(20)  not null,
    msg_id        varchar(35)  not null,
    uetr          uuid,
    created_at    timestamp with time zone not null default current_timestamp,
    xml           text         not null,
    psp_bic       varchar(11),
    ref           varchar(35),
    demo_mode     boolean      not null default false,
    psp_msg_id    varchar(35),
    constraint message_log_unique unique (direction, message_name, msg_id)
);

create index message_log_uetr on message_log (uetr);
create index message_log_ref on message_log (ref);
create index message_log_msg_id on message_log (msg_id);
create index message_log_psp_msg_id on message_log (psp_msg_id);

create sequence message_seq;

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

create table settlement_account (
    book      varchar(4)    not null check (book in ('LIVE', 'DEMO')),
    account   varchar(34)   not null,
    owner_bic varchar(11)   not null,
    currency  char(3)       not null,
    balance   numeric(18,2) not null,
    primary key (book, account)
);
insert into settlement_account (book, account, owner_bic, currency, balance) values
    ('LIVE', 'SRCPDEFFXXX', 'SRCPDEFFXXX', 'EUR', 1000000.00),
    ('LIVE', 'FXPEUR0001', 'SRCSDEFFXXX', 'EUR', 0.00),
    ('DEMO', 'SRCPDEFFXXX', 'SRCPDEFFXXX', 'EUR', 1000000.00),
    ('DEMO', 'FXPEUR0001', 'SRCSDEFFXXX', 'EUR', 0.00);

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
    last_status_request timestamp with time zone,
    created_at          timestamp with time zone not null default current_timestamp,
    updated_at          timestamp with time zone not null default current_timestamp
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
    created_at       timestamp with time zone not null default current_timestamp
);

create table availability_event (
    id          bigint generated always as identity primary key,
    direction   varchar(8)   not null check (direction in ('SENT', 'RECEIVED')),
    event_code  varchar(4)   not null,
    event_param varchar(70),
    event_desc  varchar(1000),
    event_time  timestamp with time zone not null,
    created_at  timestamp with time zone not null default current_timestamp
);

create table reconciliation_run (
    nexus_day      date         primary key,
    run_at         timestamp with time zone not null,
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
