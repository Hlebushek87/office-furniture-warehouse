package warehouse;

import java.nio.file.Path;
import java.util.List;

public final class Main {
  private Main() {}

  public static void main(String[] args) throws Exception {
    Path schema = Path.of(args.length == 0 ? "sql/schema.sql" : args[0]);
    // Одно соединение на весь сценарий: отдельные :memory: не делят данные.
    try (Warehouse warehouse = new Warehouse("jdbc:sqlite::memory:")) {
      WarehouseService service = warehouse.getService();
      service.initDb(schema);
      List<Product> products = List.of(
          new Table(0, "TABLE-001", "Стол офисный", 850000L, "ЛДСП"),
          new Chair(0, "CHAIR-001", "Стул офисный", 320000L, "Прорезиненные"),
          new Cabinet(0, "CABINET-001", "Шкаф для документов", 1450000L, 4),
          new Pedestal(0, "PEDESTAL-001", "Тумба подкатная", 560000L));
      System.out.println("Дополнительные поля не сохраняются в БД (демонстрация наследования)");
      for (Product product : products) {
        service.addProduct(product);
        System.out.println(product.getId() + ": " + product.getCategoryDescription());
      }
      Customer customer = service.createCustomer("Учебный клиент А");
      Supplier supplier = service.createSupplier("Учебный поставщик А");
      int chairId = products.get(1).getId();
      service.receiveStock(chairId, 20, supplier.getId());
      System.out.println("Приход: доступно " + service.getAvailableStock(chairId));
      int id = service.createOrder(customer.getId(), List.of(new OrderItem(chairId, 12)));
      Order order = service.getOrder(id);
      long total = service.calculateOrderTotal(id);
      System.out.printf("Заказ %d: 12 стульев, скидка %d%%, итог %d,%02d руб.%n",
          id, service.calculateDiscount(order.getTotalQuantity()), total / 100, total % 100);
      order.reserve(service, 12);
      System.out.println("Резерв: доступно " + service.getAvailableStock(chairId));
      order.ship(service, 12);
      System.out.println("Отгрузка: " + order.getStatus()
          + "; доступно " + service.getAvailableStock(chairId));
      System.out.println("Отчёт: доступное количество ниже 10 шт");
      for (WarehouseService.StockLevel row : service.generateLowStockReport(10)) {
        System.out.println(row.productId() + ": " + row.name() + "; физически "
            + row.physicalQuantity() + ", резерв " + row.reservedQuantity()
            + ", доступно " + row.availableQuantity());
      }
      int badId = service.createOrder(customer.getId(), List.of(new OrderItem(chairId, 9)));
      int before = service.getAvailableStock(chairId);
      try {
        service.reserveOrder(badId);
      } catch (InsufficientStockException e) {
        System.out.println("Ошибка: " + e.getMessage());
      }
      System.out.println("Заказ " + badId + ": " + service.getOrder(badId).getStatus()
          + "; доступно до/после попытки: " + before + "/" + service.getAvailableStock(chairId));
    }
  }
}
