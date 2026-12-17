package io.devscope.spring.boot.autoconfigure.jdbc;

import io.devscope.api.evidence.EventType;
import io.devscope.api.evidence.OperationKind;
import io.devscope.api.evidence.Outcome;
import io.devscope.evidence.model.AttributeValue;
import io.devscope.spring.boot.autoconfigure.capture.DefaultDevScopeClient;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

final class DevScopeJdbcProxies {
    private DevScopeJdbcProxies() { }

    static DataSource wrapDataSource(DataSource delegate, DefaultDevScopeClient client, int maxSqlLength,
                                     boolean captureBatchSummary) {
        return (DataSource) Proxy.newProxyInstance(
            DataSource.class.getClassLoader(), new Class<?>[] { DataSource.class },
            new DataSourceHandler(delegate, client, maxSqlLength, captureBatchSummary));
    }

    private abstract static class Handler implements InvocationHandler {
        final Object delegate;
        final DefaultDevScopeClient client;
        final int maxSqlLength;
        final boolean captureBatchSummary;

        Handler(Object delegate, DefaultDevScopeClient client, int maxSqlLength, boolean captureBatchSummary) {
            this.delegate = delegate; this.client = client; this.maxSqlLength = maxSqlLength;
            this.captureBatchSummary = captureBatchSummary;
        }

        Object invokeDelegate(Object proxy, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(delegate, args);
            } catch (InvocationTargetException ex) {
                throw ex.getCause();
            }
        }

        Object wrapperMethod(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if (name.equals("unwrap") && args != null && args.length == 1 && args[0] instanceof Class<?> type) {
                if (type.isInstance(delegate)) return delegate;
            }
            if (name.equals("isWrapperFor") && args != null && args.length == 1 && args[0] instanceof Class<?> type) {
                if (type.isInstance(delegate)) return true;
            }
            if (name.equals("equals") && args != null && args.length == 1) return proxy == args[0];
            if (name.equals("hashCode") && (args == null || args.length == 0)) return System.identityHashCode(proxy);
            return invokeDelegate(proxy, method, args);
        }
    }

    private static final class DataSourceHandler extends Handler {
        DataSourceHandler(DataSource delegate, DefaultDevScopeClient client, int maxSqlLength, boolean captureBatchSummary) {
            super(delegate, client, maxSqlLength, captureBatchSummary);
        }

        @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getName().equals("getConnection")) {
                Object result = invokeDelegate(proxy, method, args);
                return wrapConnection((Connection) result, client, maxSqlLength, captureBatchSummary);
            }
            return wrapperMethod(proxy, method, args);
        }
    }

    private static Connection wrapConnection(Connection delegate, DefaultDevScopeClient client, int maxSqlLength,
                                             boolean captureBatchSummary) {
        return (Connection) Proxy.newProxyInstance(
            Connection.class.getClassLoader(), new Class<?>[] { Connection.class },
            new ConnectionHandler(delegate, client, maxSqlLength, captureBatchSummary));
    }

    private static final class ConnectionHandler extends Handler {
        ConnectionHandler(Connection delegate, DefaultDevScopeClient client, int maxSqlLength, boolean captureBatchSummary) {
            super(delegate, client, maxSqlLength, captureBatchSummary);
        }

        @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if (name.equals("createStatement") || name.equals("prepareStatement") || name.equals("prepareCall")) {
                Object result = invokeDelegate(proxy, method, args);
                Statement statement = (Statement) result;
                String sql = args != null && args.length > 0 && args[0] instanceof String s ? s : null;
                return wrapStatement(statement, client, maxSqlLength, captureBatchSummary, sql);
            }
            return wrapperMethod(proxy, method, args);
        }
    }

    private static Statement wrapStatement(Statement delegate, DefaultDevScopeClient client, int maxSqlLength,
                                           boolean captureBatchSummary, String preparedSql) {
        Class<?>[] interfaces = delegate instanceof java.sql.CallableStatement
            ? new Class<?>[] { java.sql.CallableStatement.class, PreparedStatement.class, Statement.class }
            : delegate instanceof PreparedStatement
                ? new Class<?>[] { PreparedStatement.class, Statement.class }
                : new Class<?>[] { Statement.class };
        return (Statement) Proxy.newProxyInstance(
            Statement.class.getClassLoader(), interfaces,
            new StatementHandler(delegate, client, maxSqlLength, captureBatchSummary, preparedSql));
    }

    private static final class StatementHandler extends Handler {
        private final String preparedSql;
        private String batchSql;
        private int batchCount;

        StatementHandler(Statement delegate, DefaultDevScopeClient client, int maxSqlLength,
                         boolean captureBatchSummary, String preparedSql) {
            super(delegate, client, maxSqlLength, captureBatchSummary);
            this.preparedSql = preparedSql;
        }

        @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if (name.equals("addBatch")) {
                if (args != null && args.length == 1 && args[0] instanceof String sql) {
                    if (batchSql == null) batchSql = sql;
                    else if (!batchSql.equals(sql)) batchSql = null;
                }
                batchCount++;
                return wrapperMethod(proxy, method, args);
            }
            if (name.equals("clearBatch")) {
                batchCount = 0; batchSql = null;
                return wrapperMethod(proxy, method, args);
            }
            boolean execution = name.startsWith("execute");
            if (!execution) return wrapperMethod(proxy, method, args);

            long start = System.nanoTime();
            Outcome outcome = Outcome.SUCCESS;
            Throwable failure = null;
            try {
                return invokeDelegate(proxy, method, args);
            } catch (Throwable ex) {
                outcome = Outcome.FAILURE;
                failure = ex;
                throw ex;
            } finally {
                if (captureBatchSummary || !name.equals("executeBatch") && !name.equals("executeLargeBatch")) {
                    emit(name, args, outcome, failure, Math.max(0L, System.nanoTime() - start));
                }
                if (name.equals("executeBatch") || name.equals("executeLargeBatch")) {
                    batchCount = 0; batchSql = null;
                }
            }
        }

        private void emit(String methodName, Object[] args, Outcome outcome, Throwable failure, long durationNanos) {
            String sql = preparedSql != null ? preparedSql :
                args != null && args.length > 0 && args[0] instanceof String s ? s : batchSql;
            SqlFingerprint.Result fingerprint = SqlFingerprint.of(sql, maxSqlLength);
            boolean batch = methodName.equals("executeBatch") || methodName.equals("executeLargeBatch");
            Map<String, AttributeValue> attrs = new LinkedHashMap<>();
            attrs.put("db.statement.fingerprint", AttributeValue.ofString(fingerprint.fingerprint()));
            attrs.put("db.operation", AttributeValue.ofEnum(fingerprint.operation()));
            attrs.put("db.connection.mode", AttributeValue.ofEnum("OBSERVED_EXECUTION"));
            attrs.put("duration.nanos", AttributeValue.ofInteger(durationNanos));
            if (batch) attrs.put("db.batch.size", AttributeValue.ofInteger(Math.max(1, batchCount)));
            if (failure != null) attrs.put("exception.type", AttributeValue.ofString(failure.getClass().getName()));
            client.emitRawEvent(EventType.DB_CLIENT, batch ? "jdbc.batch" : "jdbc.execute", OperationKind.CLIENT,
                outcome, null, null, attrs, java.util.List.of(), java.util.Set.of());
        }
    }
}
