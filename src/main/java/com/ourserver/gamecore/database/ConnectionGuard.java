package com.ourserver.gamecore.database;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ParameterMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The connection handed to one piece of database work, wrapped so the work cannot take over
 * the manager's transaction control.
 *
 * <p>The wrapper refuses, with {@link IllegalStateException}:
 * <ul>
 *   <li>transaction and connection control: {@code setAutoCommit}, {@code commit},
 *       {@code rollback}, savepoints, {@code close}, {@code abort} and every other
 *       {@code Connection} setter;</li>
 *   <li>plain {@code Statement} and {@code CallableStatement}, and the {@code Statement}
 *       methods that take SQL text, so all SQL goes through {@code prepareStatement};</li>
 *   <li>SQL that {@link SqlGuard} refuses: more than one statement, transaction control,
 *       ATTACH/DETACH, and PRAGMAs outside the read-only allowlist;</li>
 *   <li>{@code unwrap}, which would hand out the real driver objects;</li>
 *   <li>any use after the work has finished, so the connection cannot be kept.</li>
 * </ul>
 *
 * <p>Statements, result sets and metadata obtained through the wrapper are wrapped as well, so
 * {@code getConnection()} or {@code getStatement()} on them leads back to this wrapper, never
 * to the real connection.
 *
 * <p>This stops mistakes, not deliberately hostile code: code running in the same JVM could
 * still reach the real objects through reflection, or open its own connection to the file.
 */
final class ConnectionGuard implements AutoCloseable {

    private static final List<Class<?>> WRAPPED_TYPES = List.of(
            Connection.class, CallableStatement.class, PreparedStatement.class, Statement.class,
            ResultSet.class, DatabaseMetaData.class, ParameterMetaData.class, ResultSetMetaData.class);

    private static final Set<String> BLOCKED_CONNECTION_METHODS = Set.of(
            "commit", "rollback", "setSavepoint", "releaseSavepoint", "close", "abort",
            "createStatement", "prepareCall");

    private static final Set<String> SQL_TEXT_STATEMENT_METHODS = Set.of(
            "execute", "executeQuery", "executeUpdate", "executeLargeUpdate", "addBatch");

    private final Connection connection;
    private volatile boolean active = true;

    ConnectionGuard(Connection real) {
        this.connection = (Connection) wrap(real);
    }

    /** The guarded connection to pass to the work. */
    Connection connection() {
        return connection;
    }

    /** Ends the lease: every later call on the connection or anything obtained from it fails. */
    @Override
    public void close() {
        active = false;
    }

    private Object wrap(Object target) {
        List<Class<?>> interfaces = new ArrayList<>();
        for (Class<?> type : WRAPPED_TYPES) {
            if (type.isInstance(target)) {
                interfaces.add(type);
            }
        }
        return Proxy.newProxyInstance(ConnectionGuard.class.getClassLoader(),
                interfaces.toArray(Class<?>[]::new), new Handler(target));
    }

    private Object wrapResult(Object result) {
        if (result instanceof Connection) {
            return connection;
        }
        for (Class<?> type : WRAPPED_TYPES) {
            if (type.isInstance(result)) {
                return wrap(result);
            }
        }
        return result;
    }

    private final class Handler implements InvocationHandler {

        private final Object target;

        private Handler(Object target) {
            this.target = target;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if (method.getDeclaringClass() == Object.class) {
                return switch (name) {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> "Guarded" + target.getClass().getSimpleName();
                };
            }
            if (!active) {
                throw new IllegalStateException("This database connection belonged to work that has finished."
                        + " Do not keep connections, statements or result sets after the work returns.");
            }
            if (name.equals("unwrap")) {
                throw new IllegalStateException("unwrap() is not allowed on GameCore database connections");
            }
            if (name.equals("isWrapperFor")) {
                return false;
            }
            if (target instanceof Connection) {
                checkConnectionCall(name, args);
            } else if (target instanceof Statement) {
                checkStatementCall(name, args);
            }
            Object result;
            try {
                result = method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
            return wrapResult(result);
        }

        private void checkConnectionCall(String name, Object[] args) {
            if (BLOCKED_CONNECTION_METHODS.contains(name) || name.startsWith("set")) {
                throw new IllegalStateException("Database work must not call Connection." + name
                        + "(). The manager controls transactions and the connection; use"
                        + " DatabaseManager.inTransaction() and prepareStatement().");
            }
            if (name.equals("prepareStatement")) {
                SqlGuard.check((String) args[0]);
            }
        }

        private void checkStatementCall(String name, Object[] args) {
            if (SQL_TEXT_STATEMENT_METHODS.contains(name) && args != null && args.length > 0
                    && args[0] instanceof String) {
                throw new IllegalStateException("Database work must not pass SQL text to Statement." + name
                        + "(String). Prepare it with Connection.prepareStatement() instead.");
            }
        }
    }
}
