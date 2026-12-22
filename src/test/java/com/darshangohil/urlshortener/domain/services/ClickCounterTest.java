package com.darshangohil.urlshortener.domain.services;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ParameterizedPreparedStatementSetter;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class ClickCounterTest {

    private JdbcTemplate jdbcTemplate;
    private ClickCounter clickCounter;
    /** id and delta of every row each successful flush wrote, in order. */
    private final List<List<long[]>> flushes = new ArrayList<>();
    private boolean databaseDown;
    /** Postgres unreachable: the failure comes when the transaction opens, before any SQL. */
    private boolean noConnection;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        var transactionManager = mock(PlatformTransactionManager.class);
        given(transactionManager.getTransaction(any())).willAnswer(call -> {
            if (noConnection) {
                throw new CannotCreateTransactionException("Could not open JPA EntityManager for transaction");
            }
            return new SimpleTransactionStatus();
        });
        given(jdbcTemplate.batchUpdate(anyString(), anyCollection(), anyInt(), any())).willAnswer(call -> {
            if (databaseDown) {
                throw new DataAccessResourceFailureException("connection refused");
            }
            List<long[]> rows = new ArrayList<>();
            ParameterizedPreparedStatementSetter<Map.Entry<Long, Long>> setter = call.getArgument(3);
            for (Map.Entry<Long, Long> row : (Collection<Map.Entry<Long, Long>>) call.getArgument(1)) {
                rows.add(new long[]{row.getKey(), row.getValue()});
                setter.setValues(mock(PreparedStatement.class), row);
            }
            flushes.add(rows);
            return new int[0][0];
        });
        clickCounter = new ClickCounter(jdbcTemplate, transactionManager);
    }

    @Test
    void aFlushWritesOneRowPerLinkWithItsTotal() {
        clickCounter.record(7L);
        clickCounter.record(3L);
        clickCounter.record(7L);

        clickCounter.flush();

        // ids in ascending order, so two instances flushing never lock rows in opposite orders
        assertThat(flushes).hasSize(1);
        assertThat(flushes.getFirst()).containsExactly(new long[]{3, 1}, new long[]{7, 2});
    }

    @Test
    void nothingPendingMeansNoQuery() {
        clickCounter.flush();
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void clicksFromAFailedFlushAreKeptForTheNextOne() {
        clickCounter.record(7L);
        databaseDown = true;
        clickCounter.flush();

        databaseDown = false;
        clickCounter.record(7L);
        clickCounter.flush();

        assertThat(flushes).hasSize(1);
        assertThat(flushes.getFirst()).containsExactly(new long[]{7, 2});
    }

    @Test
    void clicksAreKeptWhenTheTransactionCannotEvenOpen() {
        clickCounter.record(7L);
        noConnection = true;
        clickCounter.flush();

        noConnection = false;
        clickCounter.record(7L);
        clickCounter.flush();

        assertThat(flushes).hasSize(1);
        assertThat(flushes.getFirst()).containsExactly(new long[]{7, 2});
    }

    @Test
    void aFlushedClickIsNotWrittenTwice() {
        clickCounter.record(7L);
        clickCounter.flush();
        clickCounter.flush();

        assertThat(flushes).hasSize(1);
    }
}
