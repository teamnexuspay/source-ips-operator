-- Routing and test mode for relayed messages.
-- psp_bic: the PSP a message came from (or goes to), so NexusPay's answers can be delivered back.
-- ref: the correlation key that is not the Message ID (acmt.023 Verification ID, acmt.024 OrgnlId, admi.002 RltdRef).
alter table message_log add column psp_bic   varchar(11);
alter table message_log add column ref       varchar(35);
alter table message_log add column test_mode boolean not null default false;

-- admi.002 has no Message ID of its own (its key is the rejected message's ID), so the name is part of the key.
alter table message_log drop constraint message_log_direction_msg_id_key;
alter table message_log add constraint message_log_unique unique (direction, message_name, msg_id);

create index message_log_ref on message_log (ref);
create index message_log_msg_id on message_log (msg_id);
