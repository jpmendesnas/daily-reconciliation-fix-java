import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Plain-Java tests for Reconcile, no frameworks. Run from the repository folder:
 *
 *   javac -d out Reconcile.java test/ReconcileTest.java && java -cp out ReconcileTest
 *
 * Prints PASS/FAIL per test and exits with status 1 if any test fails.
 */
public class ReconcileTest {

    static int passed = 0;
    static final List<String> failures = new ArrayList<>();

    static Map<String, String> L(String pid, String amount) {
        return Map.of("payment_id", pid, "amount", amount, "status", "sent");
    }

    static Map<String, String> B(String trace, String pid, String cents, String type) {
        return Map.of("trace_id", trace, "payment_id", pid, "amount_cents", cents, "type", type);
    }

    static String result(List<Map<String, String>> ledger, List<Map<String, String>> bank, String pid) {
        return Reconcile.reconcile(ledger, bank).get(pid);
    }

    static void check(String name, Object got, Object want) {
        if (Objects.equals(got, want)) {
            passed++;
            System.out.println("PASS  " + name);
        } else {
            failures.add(name);
            System.out.println("FAIL  " + name + "  (got " + got + ", want " + want + ")");
        }
    }

    public static void main(String[] args) {
        // Fix 1: dollars vs cents, compared exactly
        check("fix1: 125.50 dollars matches 12550 cents",
                result(List.of(L("A", "125.50")), List.of(B("t1", "A", "12550", "CREDIT")), "A"), "matched");
        check("fix1: 19.99 dollars matches 1999 cents (no double rounding)",
                result(List.of(L("A", "19.99")), List.of(B("t1", "A", "1999", "CREDIT")), "A"), "matched");
        check("fix1: one cent off is amount_mismatch",
                result(List.of(L("A", "10.00")), List.of(B("t1", "A", "999", "CREDIT")), "A"), "amount_mismatch");
        check("fix1: trailing zeros are fine (1.500 = 150 cents)",
                result(List.of(L("A", "1.500")), List.of(B("t1", "A", "150", "CREDIT")), "A"), "matched");

        // Fix 2: a RETURN line means returned
        check("fix2: CREDIT then RETURN is returned",
                result(List.of(L("R", "50.00")), List.of(B("t1", "R", "5000", "CREDIT"), B("t2", "R", "5000", "RETURN")), "R"),
                "returned");
        check("fix2: payment without RETURN is not returned",
                result(List.of(L("S", "50.00")), List.of(B("t3", "S", "5000", "CREDIT"), B("t2", "R", "5000", "RETURN")), "S"),
                "matched");
        check("fix2: RETURN with no CREDIT is returned, not missing_at_bank",
                result(List.of(L("R", "50.00")), List.of(B("t2", "R", "5000", "RETURN")), "R"), "returned");

        // Fix 3: same trace_id counted once, different trace_ids both count
        check("fix3: same trace_id twice is counted once in settledCents",
                Reconcile.settledCents(List.of(B("t9", "D", "2000", "CREDIT"), B("t9", "D", "2000", "CREDIT"))),
                Map.of("D", 2000L));
        check("fix3: two trace_ids for one payment are both counted",
                Reconcile.settledCents(List.of(B("t10", "E", "1000", "CREDIT"), B("t11", "E", "2000", "CREDIT"))),
                Map.of("E", 3000L));
        check("fix3: resent line still reconciles as matched",
                result(List.of(L("D", "20.00")), List.of(B("t9", "D", "2000", "CREDIT"), B("t9", "D", "2000", "CREDIT")), "D"),
                "matched");

        // Edge cases: invalid amounts
        check("edge: more than 2 decimals is invalid_amount",
                result(List.of(L("A", "19.999")), List.of(B("t1", "A", "1999", "CREDIT")), "A"), "invalid_amount");
        check("edge: non-numeric ledger amount is invalid_amount",
                result(List.of(L("A", "abc")), List.of(B("t1", "A", "100", "CREDIT")), "A"), "invalid_amount");
        check("edge: empty ledger amount is invalid_amount",
                result(List.of(L("A", "")), List.of(B("t1", "A", "100", "CREDIT")), "A"), "invalid_amount");
        check("edge: non-numeric bank cents is invalid_amount",
                result(List.of(L("A", "5.00")), List.of(B("t1", "A", "5x", "CREDIT")), "A"), "invalid_amount");
        check("edge: unreadable bank line is skipped by settledCents",
                Reconcile.settledCents(List.of(B("t1", "A", "5x", "CREDIT"), B("t2", "A", "500", "CREDIT"))),
                Map.of("A", 500L));

        // Edge cases: payments only on one side
        check("edge: ledger payment with no bank line is missing_at_bank",
                result(List.of(L("M", "9.80")), List.of(), "M"), "missing_at_bank");
        check("edge: CREDIT-only payment not in ledger is not_in_ledger",
                result(List.of(), List.of(B("t1", "N", "300", "CREDIT")), "N"), "not_in_ledger");
        check("edge: RETURN-only payment not in ledger is still reported (returned)",
                result(List.of(), List.of(B("t1", "R", "300", "RETURN")), "R"), "returned");

        // Edge cases: trace_id conflicts
        List<Map<String, String>> otherPayment = List.of(B("t4", "D", "1000", "CREDIT"), B("t4", "X", "1000", "CREDIT"));
        check("edge: trace_id reused for another payment flags the ledger payment",
                result(List.of(L("D", "10.00")), otherPayment, "D"), "duplicated_conflict");
        check("edge: trace_id reused for another payment flags the other payment too",
                result(List.of(L("D", "10.00")), otherPayment, "X"), "duplicated_conflict");
        check("edge: trace_id reused with another amount is duplicated_conflict",
                result(List.of(L("E", "10.50")), List.of(B("t5", "E", "1050", "CREDIT"), B("t5", "E", "9999", "CREDIT")), "E"),
                "duplicated_conflict");

        // Edge cases: type matching and priority
        check("edge: lowercase type is accepted",
                result(List.of(L("F", "1.50")), List.of(B("t6", "F", "150", "credit")), "F"), "matched");
        check("edge: returned wins over an invalid ledger amount",
                result(List.of(L("R", "abc")), List.of(B("t1", "R", "100", "CREDIT"), B("t2", "R", "100", "RETURN")), "R"),
                "returned");

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        if (!failures.isEmpty()) System.exit(1);
    }
}
