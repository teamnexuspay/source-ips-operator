-- The mode header is X-Demo-Mode (a demo session upstream); the TEST book becomes the DEMO book.
alter table settlement_account drop constraint settlement_account_book_check;
update settlement_account set book = 'DEMO' where book = 'TEST';
alter table settlement_account add constraint settlement_account_book_check check (book in ('LIVE', 'DEMO'));
update settlement_leg set book = 'DEMO' where book = 'TEST';
update settlement_entry set book = 'DEMO' where book = 'TEST';
alter table message_log rename column test_mode to demo_mode;
