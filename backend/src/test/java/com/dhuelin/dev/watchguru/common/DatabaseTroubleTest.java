package com.dhuelin.dev.watchguru.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.UnexpectedRollbackException;

class DatabaseTroubleTest {

    @ParameterizedTest
    @DisplayName("what the server says about itself passes")
    @ValueSource(strings = {"08006", "40001", "40P01", "53100", "53300", "55P03", "57P01", "57P03", "57014", "58030", "25006", "25P03", "25P04"})
    void aboutTheServer(String state) {
        assertThat(DatabaseTrouble.passes(new IllegalStateException(new SQLException("no", state)))).isTrue();
    }

    @ParameterizedTest
    @DisplayName("what it says about the row does not")
    @ValueSource(strings = {"22001", "22021", "23505", "23502", "23514"})
    void aboutTheRow(String state) {
        assertThat(DatabaseTrouble.passes(new DataIntegrityViolationException("no", new SQLException("no", state)))).isFalse();
    }

    @Test
    @DisplayName("only a key that is taken is a duplicate")
    void duplicates() {
        assertThat(DatabaseTrouble.isDuplicate(new DataIntegrityViolationException("no", new SQLException("no", "23505")))).isTrue();
        assertThat(DatabaseTrouble.isDuplicate(new DataIntegrityViolationException("no", new SQLException("no", "22001")))).isFalse();
        assertThat(DatabaseTrouble.isDuplicate(new DataIntegrityViolationException("no"))).isFalse();
    }

    @Test
    @DisplayName("only the viewing's own key says that a viewing is recorded")
    void recordedViewing() {
        assertThat(DatabaseTrouble.isRecordedViewing(taken("uq_watch_event_origin"))).isTrue();
        assertThat(DatabaseTrouble.isRecordedViewing(taken("uq_watchlist_user_title"))).isFalse();
        assertThat(DatabaseTrouble.isRecordedViewing(new DataIntegrityViolationException("no"))).isFalse();
    }

    private static DataIntegrityViolationException taken(String key) {
        return new DataIntegrityViolationException("no", new org.hibernate.exception.ConstraintViolationException(
                "no", new SQLException("no", "23505"), key));
    }

    @Test
    @DisplayName("no connection and a lost race pass; a failure swallowed inside does not")
    void springsOwn() {
        assertThat(DatabaseTrouble.passes(new CannotCreateTransactionException("no connection"))).isTrue();
        assertThat(DatabaseTrouble.passes(new OptimisticLockingFailureException("changed"))).isTrue();
        assertThat(DatabaseTrouble.passes(new UnexpectedRollbackException("rolled back"))).isFalse();
        assertThat(DatabaseTrouble.passes(new IllegalStateException("something else"))).isFalse();
    }
}
