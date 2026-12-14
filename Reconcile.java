import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * Daily reconciliation: does every payment in our ledger match what the bank settled?
 *
 * data/ledger.csv           ours:      payment_id, amount (dollars, like 125.50), status
 * data/bank_settlement.csv  the bank:  trace_id, payment_id, amount_cents (like 12550), type (CREDIT or RETURN)
 *
 * Run: java Reconcile.java
 */
public class Reconcile {

    /** Cents the bank settled for each payment: {payment_id: cents}. Adds up the CREDIT lines, each trace_id once. */
    static Map<String, Long> settledCents(List<Map<String, String>> bank) {
        Map<String, Long> settled = new HashMap<>();
        Set<String> seenTraces = new HashSet<>();
        for (Map<String, String> row : bank) {
            Long cents = parseCents(row.get("amount_cents"));
            // add() returns false for a trace_id already seen: same money resent, count it once.
            // cents is checked first so an unreadable line does not claim the trace_id.
            if (isType(row, "CREDIT") && cents != null && seenTraces.add(row.get("trace_id"))) {
                settled.merge(row.get("payment_id"), cents, Long::sum);
            }
        }
        return settled;
    }

    /**
     * Return {payment_id: result}. Results, first rule that applies wins:
     * returned, duplicated_conflict, invalid_amount, missing_at_bank, not_in_ledger, matched, amount_mismatch.
     */
    static Map<String, String> reconcile(List<Map<String, String>> ledger, List<Map<String, String>> bank) {
        Map<String, Long> settled = settledCents(bank);
        Set<String> inBank = new HashSet<>();
        Set<String> returned = new HashSet<>();
        Set<String> conflicts = new HashSet<>();
        Set<String> badBankAmount = new HashSet<>();
        Map<String, Map<String, String>> firstLineOfTrace = new HashMap<>();
        for (Map<String, String> row : bank) {
            String pid = row.get("payment_id");
            inBank.add(pid);
            if (isType(row, "RETURN")) returned.add(pid);
            if (parseCents(row.get("amount_cents")) == null) badBankAmount.add(pid);
            Map<String, String> first = firstLineOfTrace.putIfAbsent(row.get("trace_id"), row);
            // Same trace_id must be the same money: a different payment or amount is a data problem, not a resend.
            if (first != null && !(Objects.equals(first.get("payment_id"), pid)
                    && Objects.equals(parseCents(first.get("amount_cents")), parseCents(row.get("amount_cents"))))) {
                conflicts.add(pid);
                conflicts.add(first.get("payment_id"));
            }
        }

        Map<String, String> results = new TreeMap<>();
        for (Map<String, String> row : ledger) {
            String pid = row.get("payment_id");
            Long cents = toCents(row.get("amount"));
            String flag = bankFlag(pid, returned, conflicts, badBankAmount);
            if (flag != null) {
                results.put(pid, flag);
            } else if (cents == null) {
                results.put(pid, "invalid_amount");
            } else if (!settled.containsKey(pid)) {
                results.put(pid, "missing_at_bank");
            } else if (cents.equals(settled.get(pid))) {
                results.put(pid, "matched");
            } else {
                results.put(pid, "amount_mismatch");
            }
        }

        // Every payment the bank mentions (CREDIT or RETURN) is reported, even with no ledger row.
        for (String pid : inBank) {
            String flag = bankFlag(pid, returned, conflicts, badBankAmount);
            results.putIfAbsent(pid, flag != null ? flag : "not_in_ledger");
        }
        return results;
    }

    /** The bank-side results, in priority order; null when the bank lines for pid are clean. */
    static String bankFlag(String pid, Set<String> returned, Set<String> conflicts, Set<String> badBankAmount) {
        if (returned.contains(pid)) return "returned";
        if (conflicts.contains(pid)) return "duplicated_conflict";
        if (badBankAmount.contains(pid)) return "invalid_amount";
        return null;
    }

    static boolean isType(Map<String, String> row, String type) {
        return type.equalsIgnoreCase(row.get("type"));
    }

    /** "125.50" dollars -> 12550 cents; null when missing, not a number, or with fractions of a cent (never rounded). */
    static Long toCents(String dollars) {
        if (dollars == null) return null;
        try {
            return new BigDecimal(dollars.trim()).movePointRight(2).longValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            return null;
        }
    }

    /** "12550" -> 12550; null when missing or not a whole number. */
    static Long parseCents(String cents) {
        if (cents == null) return null;
        try {
            return Long.parseLong(cents.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static List<Map<String, String>> load(String name) throws IOException {
        List<String> lines = Files.readAllLines(Path.of("data", name));
        String[] header = lines.get(0).split(",");
        List<Map<String, String>> rows = new ArrayList<>();
        for (String line : lines.subList(1, lines.size())) {
            if (line.isBlank()) continue;
            String[] cells = line.split(",");
            Map<String, String> row = new HashMap<>();
            // A short row gets "" for the missing cells, which then reports as invalid instead of crashing.
            for (int i = 0; i < header.length; i++) row.put(header[i].trim(), i < cells.length ? cells[i].trim() : "");
            rows.add(row);
        }
        return rows;
    }

    public static void main(String[] args) throws IOException {
        reconcile(load("ledger.csv"), load("bank_settlement.csv"))
                .forEach((pid, result) -> System.out.println(pid + "  " + result));
    }
}
