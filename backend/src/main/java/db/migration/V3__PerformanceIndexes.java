package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * Adds the list/workflow indexes without failing when they were applied manually
 * before Flyway recorded this version.
 */
public class V3__PerformanceIndexes extends BaseJavaMigration {
    private static final List<IndexDefinition> INDEXES = List.of(
        new IndexDefinition("asset_stocktake_record", "idx_asset_stocktake_record_created", "created_at, record_id"),
        new IndexDefinition("consumable_record", "idx_consumable_record_created", "created_at, record_id"),
        new IndexDefinition("asset_repair_record", "idx_asset_repair_record_created", "created_at, record_id"),
        new IndexDefinition("asset_contract_record", "idx_asset_contract_record_created", "created_at, record_id"),
        new IndexDefinition("asset_disposal_record", "idx_asset_disposal_record_created", "created_at, record_id"),
        new IndexDefinition("asset_operation_record", "idx_asset_operation_created", "created_at, operation_id"),
        new IndexDefinition("approval_request_record", "idx_approval_request_created", "created_at, request_id"),
        new IndexDefinition("approval_request_record", "idx_approval_request_status_updated",
            "request_status, updated_at")
    );

    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();
        for (IndexDefinition index : INDEXES) {
            if (hasIndex(connection, index.table(), index.name())) continue;
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("CREATE INDEX " + index.name() + " ON " + index.table()
                    + " (" + index.columns() + ")");
            } catch (SQLException error) {
                if (!isDuplicateIndex(error)) throw error;
            }
        }
    }

    private boolean hasIndex(Connection connection, String table, String index) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        for (String candidate : List.of(table, table.toUpperCase(), table.toLowerCase())) {
            try (ResultSet result = metadata.getIndexInfo(connection.getCatalog(), null, candidate, false, false)) {
                while (result.next()) {
                    if (index.equalsIgnoreCase(result.getString("INDEX_NAME"))) return true;
                }
            }
        }
        return false;
    }

    private boolean isDuplicateIndex(SQLException error) {
        return error.getErrorCode() == 1061 || "42000".equals(error.getSQLState());
    }

    private record IndexDefinition(String table, String name, String columns) {}
}
