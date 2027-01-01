package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import dev.springlens.SpringLensException;
import dev.springlens.config.SpringLensProperties;
import dev.springlens.security.LocalhostGuard;
import dev.springlens.service.ReadOnlyJdbcExecutor.ConnectionFactory;

class ReadOnlyJdbcExecutorTest {

    private SpringLensProperties properties;
    private ConnectionFactory connectionFactory;
    private Connection connection;
    private ReadOnlyJdbcExecutor executor;

    @BeforeEach
    void setUp() throws Exception {
        properties = new SpringLensProperties();
        properties.setDbUrl("jdbc:postgresql://localhost:5432/app");
        properties.setDbUser("reader");
        properties.setDbPassword("db-secret");
        connectionFactory = mock(ConnectionFactory.class);
        connection = mock(Connection.class);
        when(connectionFactory.open(anyString(), anyString(), anyString())).thenReturn(connection);
        executor = new ReadOnlyJdbcExecutor(properties, new LocalhostGuard(), connectionFactory);
    }

    @Test
    void appliesReadOnlyNonAutoCommitRollsBackAndClosesOnSuccess() throws Exception {
        String result = executor.execute(conn -> {
            assertThat(conn).isSameAs(connection);
            return "ok";
        });

        assertThat(result).isEqualTo("ok");
        verify(connectionFactory).open("jdbc:postgresql://localhost:5432/app", "reader", "db-secret");
        InOrder order = inOrder(connection);
        order.verify(connection).setReadOnly(true);
        order.verify(connection).setAutoCommit(false);
        order.verify(connection).rollback();
        order.verify(connection).close();
    }

    @Test
    void rollsBackAndClosesWhenWorkThrowsSqlException() throws Exception {
        SpringLensException ex = catchThrowableOfType(
                () -> executor.execute(conn -> {
                    throw new SQLException("relation does not exist", "42P01");
                }),
                SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("DB_ERROR");
        assertThat(ex.getMessage()).contains("42P01");
        assertThat(ex.getCause()).isInstanceOf(SQLException.class);
        assertThat(((SQLException) ex.getCause()).getSQLState()).isEqualTo("42P01");
        InOrder order = inOrder(connection);
        order.verify(connection).setReadOnly(true);
        order.verify(connection).setAutoCommit(false);
        order.verify(connection).rollback();
        order.verify(connection).close();
    }

    @Test
    void rollsBackAndClosesAndPropagatesDomainExceptions() throws Exception {
        SpringLensException original = new SpringLensException("CUSTOM", "custom failure");

        SpringLensException thrown = catchThrowableOfType(
                () -> executor.execute(conn -> {
                    throw original;
                }),
                SpringLensException.class);

        assertThat(thrown).isSameAs(original);
        verify(connection).rollback();
        verify(connection).close();
    }

    @Test
    void closesWithoutRollbackWhenSetReadOnlyFailsBeforeTheTransactionStarts() throws Exception {
        doThrow(new SQLException("read only refused", "25006")).when(connection).setReadOnly(true);

        SpringLensException ex = catchThrowableOfType(() -> executor.execute(conn -> "never"), SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("DB_ERROR");
        // No transaction was opened: a rollback would only raise a spurious driver error.
        verify(connection, never()).rollback();
        verify(connection).close();
    }

    @Test
    void rollbackFailureDoesNotHideSuccessfulResultAndConnectionIsStillClosed() throws Exception {
        doThrow(new SQLException("rollback failed")).when(connection).rollback();

        String result = executor.execute(conn -> "still ok");

        assertThat(result).isEqualTo("still ok");
        verify(connection).rollback();
        verify(connection).close();
    }

    @Test
    void closeFailureDoesNotBreakSuccessfulResult() throws Exception {
        doThrow(new SQLException("close failed")).when(connection).close();

        String result = executor.execute(conn -> "ok despite close");

        assertThat(result).isEqualTo("ok despite close");
        verify(connection).rollback();
        verify(connection).close();
    }

    @Test
    void mapsConnectionFailureToDbUnreachable() throws Exception {
        when(connectionFactory.open(anyString(), anyString(), anyString()))
                .thenThrow(new SQLException("Connection refused", "08001"));

        SpringLensException ex = catchThrowableOfType(() -> executor.execute(conn -> "never"), SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("DB_UNREACHABLE");
        assertThat(ex.getHint()).contains("SPRINGLENS_DB_URL");
        assertThat(ex.getCause()).isInstanceOf(SQLException.class);
        assertThat(((SQLException) ex.getCause()).getSQLState()).isEqualTo("08001");
    }

    @Test
    void preservesUnexpectedExceptionAsCauseForDbError() {
        IllegalStateException failure = new IllegalStateException("boom");

        SpringLensException ex = catchThrowableOfType(
                () -> executor.execute(conn -> {
                    throw failure;
                }),
                SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("DB_ERROR");
        assertThat(ex.getCause()).isSameAs(failure);
    }

    @Test
    void failsFastWhenDatabaseIsNotConfigured() {
        properties.setDbUrl("");

        SpringLensException ex = catchThrowableOfType(() -> executor.execute(conn -> "never"), SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("DB_NOT_CONFIGURED");
        verifyNoInteractions(connectionFactory);
    }

    @Test
    void revalidatesJdbcUrlOnEveryCallAndBlocksNonLocalhost() {
        properties.setDbUrl("jdbc:postgresql://db.evil.com:5432/app");

        SpringLensException ex = catchThrowableOfType(() -> executor.execute(conn -> "never"), SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("NON_LOCALHOST_DB_BLOCKED");
        verifyNoInteractions(connectionFactory);
    }

    @Test
    void doesNotOpenConnectionWhenWorkIsNeverReachedDueToValidation() {
        properties.setDbUrl("jdbc:postgresql://localhost:5432/app?host=evil.com");

        SpringLensException ex = catchThrowableOfType(() -> executor.execute(conn -> "never"), SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("FORBIDDEN_JDBC_PARAM");
        verifyNoInteractions(connectionFactory);
    }

    @Test
    void eachExecutionUsesAFreshConnection() throws Exception {
        AtomicReference<Connection> seen = new AtomicReference<>();
        executor.execute(conn -> {
            seen.set(conn);
            return null;
        });
        verify(connection, never()).setAutoCommit(true);
        assertThat(seen.get()).isSameAs(connection);
        verify(connectionFactory).open(anyString(), anyString(), anyString());
    }
}
