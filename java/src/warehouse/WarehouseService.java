package warehouse;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class WarehouseService implements Discountable {
  private final Connection conn;
  private static final List<String> TABLES = List.of(
      "products", "customers", "suppliers", "orders", "order_items", "stock_operations");

  // Неизменяемая строка отчёта; компоненты record имеют приватные final-поля.
  public record StockLevel(int productId, String name, int physicalQuantity,
                          int reservedQuantity, int availableQuantity) {}

  @FunctionalInterface
  private interface Work<T> { T run() throws Exception; }

  WarehouseService(Connection conn) { this.conn = conn; }

  private synchronized <T> T transaction(String context, Work<T> work) {
    try {
      if (!conn.getAutoCommit()) { throw new SQLException("Вложенная транзакция запрещена"); }
      conn.setAutoCommit(false);
      try {
        T result = work.run();
        conn.commit();
        return result;
      } catch (Exception | Error e) {
        try {
          conn.rollback();
        } catch (SQLException rollbackError) {
          e.addSuppressed(rollbackError);
          // Не включаем autocommit после неудачного отката: это могло бы
          // зафиксировать изменения. Такое соединение больше не используем.
          try { conn.close(); } catch (SQLException closeError) { e.addSuppressed(closeError); }
        }
        if (e instanceof ArithmeticException) {
          throw new InvalidOrderException("Переполнение: " + context, e);
        }
        if (e instanceof RuntimeException runtime) { throw runtime; }
        if (e instanceof Error error) { throw error; }
        throw new InvalidOrderException("Ошибка операции: " + context, e);
      } finally {
        if (!conn.isClosed()) { conn.setAutoCommit(true); }
      }
    } catch (SQLException e) {
      throw new InvalidOrderException("Ошибка JDBC: " + context, e);
    }
  }

  private PreparedStatement prepare(String sql, Object... args) throws SQLException {
    PreparedStatement statement = conn.prepareStatement(sql);
    try {
      for (int i = 0; i < args.length; i++) { statement.setObject(i + 1, args[i]); }
      return statement;
    } catch (SQLException e) {
      statement.close();
      throw e;
    }
  }
  private int execute(String sql, Object... args) throws SQLException {
    try (PreparedStatement statement = prepare(sql, args)) { return statement.executeUpdate(); }
  }
  private long number(String sql, Object... args) throws SQLException {
    try (PreparedStatement statement = prepare(sql, args);
         ResultSet rows = statement.executeQuery()) {
      if (!rows.next()) { throw new InvalidOrderException("Запись не найдена"); }
      return rows.getLong(1);
    }
  }
  private int newId() throws SQLException {
    return Math.toIntExact(number("SELECT last_insert_rowid()"));
  }
  private void positive(int value, String name) {
    if (value <= 0) { throw new InvalidOrderException(name + " должно быть > 0"); }
  }
  private void requireRecord(String table, String key, int id) throws SQLException {
    positive(id, "ID");
    // table/key передаются исключительно константами из самого сервиса.
    if (number("SELECT COUNT(*) FROM " + table + " WHERE " + key + " = ?", id) == 0) {
      throw new InvalidOrderException("Не найдена запись " + table + ", ID " + id);
    }
  }

  public void initDb(Path schema) {
    transaction("инициализация", () -> {
      long count = number("SELECT COUNT(*) FROM sqlite_schema WHERE type IN ('table','view') "
          + "AND name NOT LIKE 'sqlite_%'");
      if (count == 0) {
        SqlFiles.executeSqlFile(conn, schema);
      } else {
        for (String table : TABLES) {
          if (number("SELECT COUNT(*) FROM sqlite_schema WHERE type='table' AND name=?", table) != 1) {
            throw new InvalidOrderException("Неполная схема: " + table);
          }
        }
        if (number("SELECT COUNT(*) FROM sqlite_schema WHERE type='view' AND name='stock_balances'") != 1) {
          throw new InvalidOrderException("Нет представления stock_balances");
        }
      }
      return null;
    });
  }

  public int addProduct(Product product) {
    int id = transaction("добавление товара", () -> {
      if (product == null || product.getId() != 0) {
        throw new InvalidOrderException("Новый товар должен иметь ID 0");
      }
      if (number("SELECT COUNT(*) FROM products WHERE sku=?", product.getSku()) != 0) {
        throw new InvalidOrderException("Артикул уже существует: " + product.getSku());
      }
      execute("INSERT INTO products(sku,name,category,price_kopecks) VALUES(?,?,?,?)",
          product.getSku(), product.getName(), product.getCategory(), product.getPriceKopecks());
      return newId();
    });
    product.setId(id);
    return id;
  }
  public Customer createCustomer(String name) {
    return transaction("создание клиента", () -> {
      if (name == null || name.isBlank()) { throw new InvalidOrderException("Укажите клиента"); }
      execute("INSERT INTO customers(name) VALUES(?)", name);
      return new Customer(newId(), name);
    });
  }
  public Supplier createSupplier(String name) {
    return transaction("создание поставщика", () -> {
      if (name == null || name.isBlank()) { throw new InvalidOrderException("Укажите поставщика"); }
      execute("INSERT INTO suppliers(name) VALUES(?)", name);
      return new Supplier(newId(), name);
    });
  }

  public void updateProductPrice(int productId, long price) {
    transaction("изменение цены товара " + productId, () -> {
      requireRecord("products", "product_id", productId);
      if (price < 0) {
        throw new InvalidOrderException("Цена не может быть отрицательной");
      }
      execute("UPDATE products SET price_kopecks=? WHERE product_id=?", price, productId);
      return null;
    });
  }

  private StockLevel stock(int productId) throws SQLException {
    positive(productId, "ID товара");
    try (PreparedStatement statement = prepare(
        "SELECT p.name,b.* FROM stock_balances b JOIN products p "
        + "ON p.product_id=b.product_id WHERE b.product_id=?", productId);
         ResultSet rows = statement.executeQuery()) {
      if (!rows.next()) { throw new InvalidOrderException("Товар " + productId + " не найден"); }
      return stockRow(rows);
    }
  }
  private StockLevel stockRow(ResultSet rows) throws SQLException {
    return new StockLevel(Math.toIntExact(rows.getLong("product_id")), rows.getString("name"),
        Math.toIntExact(rows.getLong("physical_quantity")),
        Math.toIntExact(rows.getLong("reserved_quantity")),
        Math.toIntExact(rows.getLong("available_quantity")));
  }
  public int receiveStock(int productId, int quantity, int supplierId) {
    return transaction("приход товара " + productId, () -> {
      positive(quantity, "Количество");
      requireRecord("suppliers", "supplier_id", supplierId);
      try {
        Math.addExact(stock(productId).physicalQuantity(), quantity);
      } catch (ArithmeticException e) {
        // Переполнение прихода не относится к заказу.
        throw new IllegalArgumentException("Переполнение количества при поступлении", e);
      }
      execute("INSERT INTO stock_operations(product_id,operation_type,quantity,supplier_id) "
          + "VALUES(?,'receipt',?,?)", productId, quantity, supplierId);
      return newId();
    });
  }
  public int getAvailableStock(int productId) {
    return transaction("остаток товара " + productId, () -> stock(productId).availableQuantity());
  }
  @Override public int calculateDiscount(int totalQty) {
    if (totalQty < 0) { throw new InvalidOrderException("Количество не может быть отрицательным"); }
    if (totalQty >= 100) { return 15; }
    if (totalQty >= 50) { return 10; }
    return totalQty >= 10 ? 5 : 0;
  }
  private long total(Order order) {
    long subtotal = 0;
    for (OrderItem item : order.getItems().values()) {
      subtotal = Math.addExact(subtotal,
          Math.multiplyExact(item.getUnitPriceKopecks(), (long) item.getQuantity()));
    }
    // Числитель в сотых долях копейки: +50 и /100 округляют половину вверх.
    long numerator = Math.multiplyExact(subtotal, 100L - calculateDiscount(order.getTotalQuantity()));
    return Math.addExact(numerator, 50L) / 100L;
  }
  public long calculateOrderTotal(int orderId) {
    return transaction("сумма заказа " + orderId, () -> total(loadOrder(orderId)));
  }

  private Order loadOrder(int orderId) throws SQLException {
    positive(orderId, "ID заказа");
    try (PreparedStatement statement = prepare("SELECT * FROM orders WHERE order_id=?", orderId);
         ResultSet rows = statement.executeQuery()) {
      if (!rows.next()) { throw new InvalidOrderException("Заказ " + orderId + " не найден"); }
      int customerId = Math.toIntExact(rows.getLong("customer_id"));
      String date = rows.getString("created_at");
      OrderStatus status = OrderStatus.fromDatabase(rows.getString("status"));
      Map<Integer, OrderItem> items = new LinkedHashMap<>();
      try (PreparedStatement positions = prepare(
          "SELECT * FROM order_items WHERE order_id=? ORDER BY product_id", orderId);
           ResultSet itemRows = positions.executeQuery()) {
        while (itemRows.next()) {
          OrderItem item = new OrderItem(Math.toIntExact(itemRows.getLong("product_id")),
              Math.toIntExact(itemRows.getLong("quantity")), itemRows.getLong("unit_price_kopecks"));
          items.put(item.getProductId(), item);
        }
      }
      return new Order(orderId, customerId, date, status, items);
    }
  }
  public Order getOrder(int orderId) {
    return transaction("чтение заказа " + orderId, () -> loadOrder(orderId));
  }
  private void insertItem(int orderId, int productId, int quantity) throws SQLException {
    positive(quantity, "Количество");
    requireRecord("products", "product_id", productId);
    if (number("SELECT COUNT(*) FROM order_items WHERE order_id=? AND product_id=?",
        orderId, productId) != 0) {
      throw new InvalidOrderException("Товар " + productId + " уже есть в заказе " + orderId
          + "; используйте updateOrderItem");
    }
    long price = number("SELECT price_kopecks FROM products WHERE product_id=?", productId);
    execute("INSERT INTO order_items VALUES(?,?,?,?)", orderId, productId, quantity, price);
  }
  public int createOrder(int customerId, List<OrderItem> items) {
    return transaction("создание заказа", () -> {
      requireRecord("customers", "customer_id", customerId);
      if (items == null || items.isEmpty()) { throw new InvalidOrderException("Пустой заказ"); }
      execute("INSERT INTO orders(customer_id) VALUES(?)", customerId);
      int id = newId();
      for (OrderItem item : items) {
        if (item == null) { throw new InvalidOrderException("Пустая позиция заказа"); }
        // Переданная цена игнорируется: сохраняется цена каталога в момент создания.
        insertItem(id, item.getProductId(), item.getQuantity());
      }
      total(loadOrder(id));
      return id;
    });
  }
  public void addOrderItem(int orderId, int productId, int quantity) {
    transaction("добавление позиции заказа " + orderId, () -> {
      loadOrder(orderId).requireStatus("изменить", OrderStatus.DRAFT);
      insertItem(orderId, productId, quantity);
      total(loadOrder(orderId));
      return null;
    });
  }
  public void updateOrderItem(int orderId, int productId, int quantity) {
    updateOrderItem(orderId, productId, quantity, null);
  }
  public void updateOrderItem(int orderId, int productId, int quantity, Long price) {
    transaction("изменение позиции заказа " + orderId, () -> {
      loadOrder(orderId).requireStatus("изменить", OrderStatus.DRAFT);
      positive(productId, "ID товара");
      positive(quantity, "Количество");
      if (price != null && price < 0) { throw new InvalidOrderException("Отрицательная цена"); }
      int changed = execute("UPDATE order_items SET quantity=?, "
          + "unit_price_kopecks=COALESCE(?,unit_price_kopecks) WHERE order_id=? AND product_id=?",
          quantity, price, orderId, productId);
      if (changed == 0) { throw new InvalidOrderException("Позиция не найдена"); }
      total(loadOrder(orderId));
      return null;
    });
  }
  public void removeOrderItem(int orderId, int productId) {
    transaction("удаление позиции заказа " + orderId, () -> {
      loadOrder(orderId).requireStatus("изменить", OrderStatus.DRAFT);
      positive(productId, "ID товара");
      if (execute("DELETE FROM order_items WHERE order_id=? AND product_id=?", orderId, productId) == 0) {
        throw new InvalidOrderException("Позиция не найдена");
      }
      return null;
    });
  }

  private void checkStock(Order order, boolean shipping) throws SQLException {
    for (OrderItem item : order.getItems().values()) {
      StockLevel level = stock(item.getProductId());
      boolean insufficient = shipping
          ? level.physicalQuantity() < level.reservedQuantity()
          : level.availableQuantity() < item.getQuantity();
      if (insufficient) {
        throw new InsufficientStockException("Недостаточно товара " + item.getProductId()
            + ": требуется " + item.getQuantity() + ", доступно " + level.availableQuantity());
      }
    }
  }
  private void saveStatus(Order order) throws SQLException {
    execute("UPDATE orders SET status=? WHERE order_id=?", order.getStatus().toDatabase(), order.getId());
  }
  public void reserveOrder(int orderId) { reserveOrder(orderId, null); }
  Order reserveOrder(int orderId, Integer qty) {
    return transaction("резервирование заказа " + orderId, () -> {
      Order order = loadOrder(orderId);
      order.requireStatus("зарезервировать", OrderStatus.DRAFT);
      if (order.getItems().isEmpty()) { throw new InvalidOrderException("Нельзя зарезервировать пустой заказ"); }
      order.reserve(qty == null ? order.getTotalQuantity() : qty);
      checkStock(order, false);
      saveStatus(order);
      return order;
    });
  }
  public void cancelOrder(int orderId) {
    transaction("отмена заказа " + orderId, () -> {
      Order order = loadOrder(orderId);
      order.requireStatus("отменить", OrderStatus.DRAFT, OrderStatus.RESERVED);
      execute("UPDATE orders SET status='cancelled' WHERE order_id=?", orderId);
      return null;
    });
  }
  public void shipOrder(int orderId) { shipOrder(orderId, null); }
  Order shipOrder(int orderId, Integer qty) {
    return transaction("отгрузка заказа " + orderId, () -> {
      Order order = loadOrder(orderId);
      order.requireStatus("отгрузить", OrderStatus.RESERVED);
      order.ship(qty == null ? order.getTotalQuantity() : qty);
      checkStock(order, true);
      for (OrderItem item : order.getItems().values()) {
        execute("INSERT INTO stock_operations(product_id,operation_type,quantity,order_id) "
            + "VALUES(?,'shipment',?,?)", item.getProductId(), item.getQuantity(), orderId);
      }
      saveStatus(order);
      return order;
    });
  }
  public List<StockLevel> generateLowStockReport(int threshold) {
    return transaction("отчёт об остатках", () -> {
      if (threshold < 0) { throw new InvalidOrderException("Порог не может быть отрицательным"); }
      List<StockLevel> result = new ArrayList<>();
      try (PreparedStatement statement = prepare("SELECT p.name,b.* FROM stock_balances b "
          + "JOIN products p ON p.product_id=b.product_id WHERE b.available_quantity<? "
          + "ORDER BY b.available_quantity,b.product_id", threshold);
           ResultSet rows = statement.executeQuery()) {
        while (rows.next()) { result.add(stockRow(rows)); }
      }
      return List.copyOf(result);
    });
  }
}
