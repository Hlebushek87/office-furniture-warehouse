package warehouse;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;

public final class Warehouse implements AutoCloseable {
  private final Connection connection;
  private final WarehouseService service;

  public Warehouse(String url) throws SQLException {
    Properties properties = new Properties();
    // Xerial начинает BEGIN IMMEDIATE при setAutoCommit(false).
    properties.setProperty("transaction_mode", "IMMEDIATE");
    properties.setProperty("busy_timeout", "5000");
    connection = DriverManager.getConnection(url, properties);
    try (Statement statement = connection.createStatement()) {
      // Обязательно до начала транзакций на каждом новом соединении.
      statement.execute("PRAGMA foreign_keys = ON");
    } catch (SQLException e) {
      connection.close();
      throw e;
    }
    service = new WarehouseService(connection);
  }
  public WarehouseService getService() { return service; }
  @Override public void close() throws SQLException { connection.close(); }
}
