package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.springlens.service.NPlusOneDetector.Alert;
import dev.springlens.service.NPlusOneDetector.QueryCount;

class NPlusOneDetectorTest {

    private static final String ORDER_ITEMS = "select o1_0.order_id, o1_0.product_id from order_items o1_0 where o1_0.order_id = ?";
    private static final String ORDERS = "select o1_0.id, o1_0.status from orders o1_0 where o1_0.id = ?";

    @Test
    void threeExecutionsDoNotTriggerAnAlert() {
        List<String> queries = List.of(ORDER_ITEMS, ORDER_ITEMS, ORDER_ITEMS, ORDERS);
        List<QueryCount> counts = NPlusOneDetector.aggregate(queries);

        assertThat(counts).containsExactly(new QueryCount(ORDER_ITEMS, 3), new QueryCount(ORDERS, 1));
        assertThat(NPlusOneDetector.alerts(counts)).isEmpty();
        assertThat(NPlusOneDetector.alertsFromQueries(queries)).isEmpty();
    }

    @Test
    void fourExecutionsTriggerAnAlertWithTheExactCount() {
        List<String> queries = List.of(ORDER_ITEMS, ORDER_ITEMS, ORDER_ITEMS, ORDER_ITEMS);

        List<QueryCount> counts = NPlusOneDetector.aggregate(queries);
        List<Alert> alerts = NPlusOneDetector.alerts(counts);

        assertThat(counts).containsExactly(new QueryCount(ORDER_ITEMS, 4));
        assertThat(alerts).containsExactly(new Alert(ORDER_ITEMS, 4));
        assertThat(NPlusOneDetector.DEFAULT_THRESHOLD).isEqualTo(3);
    }

    @Test
    void aggregatesMultipleQueriesSortedByCountDescendingThenSql() {
        String queryA = "select a from t where id = ?";
        String queryB = "select b from t where id = ?";
        String queryC = "select c from t where id = ?";
        List<String> queries = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            queries.add(queryB);
        }
        for (int i = 0; i < 4; i++) {
            queries.add(queryA);
        }
        queries.add(queryC);
        queries.add(queryA);

        List<QueryCount> counts = NPlusOneDetector.aggregate(queries);
        List<Alert> alerts = NPlusOneDetector.alerts(counts);

        assertThat(counts).containsExactly(
                new QueryCount(queryA, 5),
                new QueryCount(queryB, 5),
                new QueryCount(queryC, 1));
        assertThat(alerts).containsExactly(new Alert(queryA, 5), new Alert(queryB, 5));
    }

    @Test
    void alertsKeepAggregateOrderAndExactCounts() {
        List<QueryCount> counts = List.of(
                new QueryCount("select z", 7),
                new QueryCount("select a", 3),
                new QueryCount("select b", 4));
        assertThat(NPlusOneDetector.alerts(counts)).containsExactly(
                new Alert("select z", 7), new Alert("select b", 4));
    }

    @Test
    void handlesEmptyAndNullInputs() {
        assertThat(NPlusOneDetector.aggregate(null)).isEmpty();
        assertThat(NPlusOneDetector.aggregate(List.of())).isEmpty();
        assertThat(NPlusOneDetector.alerts(null)).isEmpty();
        assertThat(NPlusOneDetector.alertsFromQueries(List.of())).isEmpty();
    }
}
