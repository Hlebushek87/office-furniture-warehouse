package warehouse;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.Set;

public final class SqlFiles {
  private SqlFiles() {}

  public static void executeSqlFile(Connection conn, Path path)
      throws IOException, SQLException {
    if (conn.getAutoCommit()) { throw new SQLException("Нужна внешняя транзакция"); }
    Set<String> wrappers = Set.of("BEGIN;", "COMMIT;", "PRAGMA FOREIGN_KEYS = ON;");
    StringBuilder sql = new StringBuilder();
    // Helper рассчитан на принятый schema.sql: нет триггеров и строковых
    // литералов с точкой с запятой. JDBC execute не исполняет файл целиком
    // как скрипт; каждую завершённую команду передаём отдельно.
    try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8);
         Statement statement = conn.createStatement()) {
      String line;
      while ((line = reader.readLine()) != null) {
        String trimmed = line.trim();
        if (trimmed.startsWith("--") || wrappers.contains(trimmed.toUpperCase(Locale.ROOT))) {
          continue;
        }
        sql.append(line).append('\n');
        if (trimmed.endsWith(";")) {
          statement.execute(sql.toString());
          sql.setLength(0);
        }
      }
      if (!sql.toString().isBlank()) { throw new SQLException("Незавершённая SQL-команда"); }
    }
  }
}
