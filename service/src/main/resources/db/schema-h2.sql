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
    test_mode     boolean      not null default false,
    constraint message_log_unique unique (direction, message_name, msg_id)
);

create index message_log_uetr on message_log (uetr);
