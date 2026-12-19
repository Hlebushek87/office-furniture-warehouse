package warehouse;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public final class Order implements StockMovable {
  private final int id;
  private final int customerId;
  private final String createdAt;
  private OrderStatus status;
  private Map<Integer, OrderItem> items;

  Order(int id, int customerId, String createdAt, OrderStatus status,
      Map<Integer, OrderItem> items) {
    this.id = id;
    this.customerId = customerId;
    this.createdAt = createdAt;
    this.status = status;
    this.items = Collections.unmodifiableMap(new LinkedHashMap<>(items));
  }
  public int getId() { return id; }
  public int getCustomerId() { return customerId; }
  public String getCreatedAt() { return createdAt; }
  public OrderStatus getStatus() { return status; }
  public Map<Integer, OrderItem> getItems() { return items; }

  public int getTotalQuantity() {
    try {
      int total = 0;
      for (OrderItem item : items.values()) { total = Math.addExact(total, item.getQuantity()); }
      return total;
    } catch (ArithmeticException e) {
      throw new InvalidOrderException("Переполнение количества заказа " + id, e);
    }
  }
  void requireStatus(String action, OrderStatus... allowed) {
    for (OrderStatus value : allowed) { if (status == value) { return; } }
    throw new InvalidStatusTransitionException("Нельзя " + action + " заказ " + id
        + ": ожидался " + java.util.Arrays.toString(allowed)
        + ", текущий — " + status);
  }
  private void requireWhole(int qty) {
    if (qty <= 0 || qty != getTotalQuantity()) {
      throw new InvalidOrderException("Операция требует полного количества заказа " + id);
    }
  }
  // Методы интерфейса меняют только объект, не БД. Сервис использует их
  // на свежезагруженном заказе внутри транзакции.
  @Override public void reserve(int qty) {
    requireStatus("зарезервировать", OrderStatus.DRAFT);
    requireWhole(qty);
    status = OrderStatus.RESERVED;
  }
  @Override public void ship(int qty) {
    requireStatus("отгрузить", OrderStatus.RESERVED);
    requireWhole(qty);
    status = OrderStatus.SHIPPED;
  }
  public void reserve(WarehouseService service, int qty) {
    refresh(service.reserveOrder(id, qty));
  }
  public void ship(WarehouseService service, int qty) {
    refresh(service.shipOrder(id, qty));
  }
  private void refresh(Order fresh) {
    // Обновляем снимок объекта только после успешного COMMIT.
    status = fresh.status;
    items = fresh.items;
  }
}
