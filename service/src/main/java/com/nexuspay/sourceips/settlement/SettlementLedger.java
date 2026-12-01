package com.nexuspay.sourceips.settlement;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * The simulated IPS ledger (README 3.4-3.5, spec step 3). A payment's first leg moves the interbank amount from the
 * Source PSP's settlement account to the FX provider's account at the Source SAP straight away and stays reversible
 * (PENDING) until NexusPay's pacs.002: ACCC makes it FINAL, RJCT or BLCK reverses it. Demo payments (X-Demo-Mode) use the DEMO book.
 */
@Repository
public class SettlementLedger {

    public enum Book {
        LIVE, DEMO;
        public static Book of(boolean demoMode) { return demoMode ? DEMO : LIVE; }
    }

    /** What happened to a payment's first leg; the refusals carry the pacs.002 reason code. */
    public enum Outcome {
        SETTLED(null), ALREADY_SETTLED(null), UNKNOWN_ACCOUNT("AC01"), WRONG_CURRENCY("AM03"), INSUFFICIENT_FUNDS("AM04");

        private final String reasonCode;
        Outcome(String reasonCode) { this.reasonCode = reasonCode; }
        public String reasonCode() { return reasonCode; }
        public boolean refused() { return reasonCode != null; }
    }

    public record Account(Book book, String account, String ownerBic, String currency, BigDecimal balance) { }

    public record Leg(UUID uetr, Book book, String debtorAccount, String creditorAccount, BigDecimal amount, String currency,
                      String status, String pspBic, String msgId, String reason, int statusRequests, Instant createdAt) { }

    private final JdbcClient jdbc;

    public SettlementLedger(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Settles the first leg: debits the PSP's account (named by its BIC), credits the FX provider's account. */
    @Transactional
    public Outcome settle(UUID uetr, Book book, String pspBic, String creditorAccount, BigDecimal amount, String currency, String msgId) {
        if (leg(uetr).isPresent()) {
            return Outcome.ALREADY_SETTLED;
        }
        Optional<Account> debtor = account(book, pspBic);
        Optional<Account> creditor = account(book, creditorAccount);
        if (debtor.isEmpty() || creditor.isEmpty()) {
            return Outcome.UNKNOWN_ACCOUNT;
        }
        if (!debtor.get().currency().equals(currency) || !creditor.get().currency().equals(currency)) {
            return Outcome.WRONG_CURRENCY;
        }
        int debited = jdbc.sql("update settlement_account set balance = balance - :amt where book = :book and account = :acct and balance >= :amt")
                .param("amt", amount).param("book", book.name()).param("acct", pspBic).update();
        if (debited == 0) {
            return Outcome.INSUFFICIENT_FUNDS;
        }
        move(book, creditorAccount, amount);
        jdbc.sql("""
                insert into settlement_leg (uetr, book, debtor_account, creditor_account, amount, currency, status, psp_bic, msg_id)
                values (:uetr, :book, :debtor, :creditor, :amt, :ccy, 'PENDING', :psp, :msgId)""")
                .param("uetr", uuid(uetr)).param("book", book.name()).param("debtor", pspBic).param("creditor", creditorAccount)
                .param("amt", amount).param("ccy", currency).param("psp", pspBic).param("msgId", msgId).update();
        entry(uetr, book, "SETTLE", pspBic, creditorAccount, amount, currency);
        return Outcome.SETTLED;
    }

    /** pacs.002 ACCC: the leg can no longer be reversed. False if it was not pending. */
    @Transactional
    public boolean finalise(UUID uetr) {
        return jdbc.sql("update settlement_leg set status = 'FINAL', updated_at = now() where uetr = :u and status = 'PENDING'")
                .param("u", uuid(uetr)).update() == 1;
    }

    /** RJCT, BLCK or a refusal by NexusPay: the money goes back to the PSP. False if it was not pending. */
    @Transactional
    public boolean reverse(UUID uetr, String reason) {
        Optional<Leg> leg = jdbc.sql("select * from settlement_leg where uetr = :u and status = 'PENDING' for update")
                .param("u", uuid(uetr)).query(SettlementLedger::leg).optional();
        if (leg.isEmpty()) {
            return false;
        }
        Leg l = leg.get();
        move(l.book(), l.debtorAccount(), l.amount());
        move(l.book(), l.creditorAccount(), l.amount().negate());
        jdbc.sql("update settlement_leg set status = 'REVERSED', reason = :r, updated_at = now() where uetr = :u")
                .param("r", reason).param("u", uuid(uetr)).update();
        entry(uetr, l.book(), "REVERSE", l.creditorAccount(), l.debtorAccount(), l.amount(), l.currency());
        return true;
    }

    /**
     * NexusPay refused the payment outright (4xx): reverse the leg and release the UETR, so a corrected pacs.008 from
     * the PSP settles again. The entries stay for audit.
     */
    @Transactional
    public void reverseAndRelease(UUID uetr, String reason) {
        reverse(uetr, reason);
        jdbc.sql("delete from settlement_leg where uetr = :u and status = 'REVERSED'").param("u", uuid(uetr)).update();
    }

    public Optional<Leg> leg(UUID uetr) {
        return uetr == null ? Optional.empty()
                : jdbc.sql("select * from settlement_leg where uetr = :u").param("u", uuid(uetr)).query(SettlementLedger::leg).optional();
    }

    public Optional<Account> account(Book book, String account) {
        return account == null ? Optional.empty()
                : jdbc.sql("select book, account, owner_bic, currency, balance from settlement_account where book = :b and account = :a")
                        .param("b", book.name()).param("a", account).query(SettlementLedger::account).optional();
    }

    public List<Account> accounts(Book book) {
        return jdbc.sql("select book, account, owner_bic, currency, balance from settlement_account where book = :b order by account")
                .param("b", book.name()).query(SettlementLedger::account).list();
    }

    public BigDecimal balance(Book book, String account) {
        return account(book, account).map(Account::balance).orElseThrow();
    }

    /** Pending legs older than {@code sentBefore} whose last pacs.028 (if any) was before {@code lastBefore}. */
    public List<Leg> dueForStatusRequest(Instant sentBefore, Instant lastBefore, int maxRequests) {
        return jdbc.sql("""
                select * from settlement_leg where status = 'PENDING' and created_at <= :sent and status_requests < :max
                and (last_status_request is null or last_status_request <= :last) order by created_at limit 100""")
                .param("sent", Timestamp.from(sentBefore)).param("max", maxRequests).param("last", Timestamp.from(lastBefore))
                .query(SettlementLedger::leg).list();
    }

    public void statusRequested(UUID uetr) {
        jdbc.sql("update settlement_leg set status_requests = status_requests + 1, last_status_request = now() where uetr = :u")
                .param("u", uuid(uetr)).update();
    }

    /** Legs created in [from, to), for reconciliation. */
    public List<Leg> createdBetween(Book book, Instant from, Instant to) {
        return jdbc.sql("select * from settlement_leg where book = :b and created_at >= :f and created_at < :t order by created_at")
                .param("b", book.name()).param("f", Timestamp.from(from)).param("t", Timestamp.from(to))
                .query(SettlementLedger::leg).list();
    }

    private void move(Book book, String account, BigDecimal amount) {
        jdbc.sql("update settlement_account set balance = balance + :amt where book = :b and account = :a")
                .param("amt", amount).param("b", book.name()).param("a", account).update();
    }

    private void entry(UUID uetr, Book book, String kind, String debit, String credit, BigDecimal amount, String currency) {
        jdbc.sql("""
                insert into settlement_entry (uetr, book, kind, debit_account, credit_account, amount, currency)
                values (:u, :b, :k, :d, :c, :amt, :ccy)""")
                .param("u", uuid(uetr)).param("b", book.name()).param("k", kind).param("d", debit).param("c", credit)
                .param("amt", amount).param("ccy", currency).update();
    }

    private static SqlParameterValue uuid(UUID u) {
        return new SqlParameterValue(Types.OTHER, u);
    }

    private static Account account(ResultSet rs, int i) throws SQLException {
        return new Account(Book.valueOf(rs.getString("book")), rs.getString("account"), rs.getString("owner_bic"),
                rs.getString("currency"), rs.getBigDecimal("balance"));
    }

    private static Leg leg(ResultSet rs, int i) throws SQLException {
        return new Leg(rs.getObject("uetr", UUID.class), Book.valueOf(rs.getString("book")), rs.getString("debtor_account"),
                rs.getString("creditor_account"), rs.getBigDecimal("amount"), rs.getString("currency"), rs.getString("status"),
                rs.getString("psp_bic"), rs.getString("msg_id"), rs.getString("reason"), rs.getInt("status_requests"),
                rs.getTimestamp("created_at").toInstant());
    }
}
