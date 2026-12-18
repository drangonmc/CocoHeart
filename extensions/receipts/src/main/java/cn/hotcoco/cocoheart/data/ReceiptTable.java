package cn.hotcoco.cocoheart.data;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/** SQLite 和 MySQL 共用。私有和共享范围由提供者选定，不接受调用方传入的表名。 */
final class ReceiptTable {
    private ReceiptTable() {}

    static Optional<ReceiptService.Receipt> find(Connection connection, String space, UUID id) throws SQLException {
        try (var query = connection.prepareStatement(
                "SELECT actor, amount FROM cocoheart_receipts WHERE space_id=? AND request_id=?")) {
            query.setString(1, space);
            query.setString(2, id.toString());
            try (var rows = query.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                return Optional.of(new ReceiptService.Receipt(UUID.fromString(rows.getString(1)), rows.getLong(2)));
            }
        }
    }

    static ReceiptService.Result record(Connection connection, String space, UUID id, ReceiptService.Receipt value)
            throws SQLException {
        // 单条插入由数据库保证同一业务号只能赢一次。不能先查后改，更不能把所有写入错误当成重复。
        if (!connection.getAutoCommit()) throw new SQLException("Requires a dedicated auto-commit connection");
        try (var insert = connection.prepareStatement(
                "INSERT INTO cocoheart_receipts(space_id,request_id,actor,amount) VALUES(?,?,?,?)")) {
            insert.setString(1, space);
            insert.setString(2, id.toString());
            insert.setString(3, value.actor().toString());
            insert.setLong(4, value.amount());
            if (insert.executeUpdate() != 1) throw new SQLException("Receipt was not accepted");
            return ReceiptService.Result.ADDED;
        } catch (SQLException failure) {
            if (failure.getErrorCode() != 19 && failure.getErrorCode() != 1062) throw failure;
            var previous = find(connection, space, id);
            if (previous.isEmpty()) throw failure;
            return previous.get().equals(value) ? ReceiptService.Result.REPEATED : ReceiptService.Result.CONFLICT;
        }
    }
}
