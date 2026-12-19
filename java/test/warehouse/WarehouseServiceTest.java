package warehouse;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class WarehouseServiceTest {
  private Warehouse warehouse;
  private WarehouseService service;

  @BeforeEach
  void setup() throws Exception {
    warehouse = new Warehouse("jdbc:sqlite::memory:");
    service = warehouse.getService();
    service.initDb(Path.of(System.getProperty("warehouse.schema", "sql/schema.sql")));
    service.addProduct(new Table(0, "T", "Стол", 850000, "ЛДСП"));
    service.addProduct(new Chair(0, "C", "Стул", 320000, "Резина"));
    service.addProduct(new Cabinet(0, "S", "Шкаф", 1450000, 4));
    service.addProduct(new Pedestal(0, "P", "Тумба", 560000));
    service.createCustomer("Учебный клиент");
    service.createSupplier("Учебный поставщик");
    service.receiveStock(1, 30, 1);
    service.receiveStock(2, 120, 1);
    service.receiveStock(3, 15, 1);
  }

  @AfterEach
  void close() throws Exception {
    if (warehouse != null) { warehouse.close(); }
  }

  private int order(int quantity) {
    return service.createOrder(1, List.of(new OrderItem(2, quantity)));
  }
  private WarehouseService.StockLevel chair() {
    return service.generateLowStockReport(Integer.MAX_VALUE).stream()
        .filter(row -> row.productId() == 2).findFirst().orElseThrow();
  }

  @Test void receipt() {
    service.receiveStock(2, 20, 1);
    assertEquals(140, service.getAvailableStock(2));
  }

  @Test void insufficientStock() {
    int id = order(121);
    var before = service.generateLowStockReport(Integer.MAX_VALUE);
    assertThrows(InsufficientStockException.class, () -> service.reserveOrder(id));
    assertEquals(before, service.generateLowStockReport(Integer.MAX_VALUE));
    assertEquals(OrderStatus.DRAFT, service.getOrder(id).getStatus());
    assertEquals(121, service.getOrder(id).getTotalQuantity());
  }

  @ParameterizedTest
  @CsvSource({"9,0", "10,5", "49,5", "50,10", "99,10", "100,15"})
  void discount(int quantity, int percent) {
    assertEquals(percent, service.calculateDiscount(quantity));
  }

  @Test void reserve() {
    int id = order(12);
    assertEquals(120, service.getAvailableStock(2));
    service.reserveOrder(id);
    assertEquals(new WarehouseService.StockLevel(2, "Стул", 120, 12, 108), chair());
  }

  @Test void ship() {
    int id = order(120);
    service.reserveOrder(id);
    service.shipOrder(id);
    assertEquals(OrderStatus.SHIPPED, service.getOrder(id).getStatus());
    assertEquals(new WarehouseService.StockLevel(2, "Стул", 0, 0, 0), chair());
  }

  @ParameterizedTest @ValueSource(booleans = {false, true})
  void cancel(boolean reserved) {
    int id = order(12);
    if (reserved) { service.reserveOrder(id); }
    service.cancelOrder(id);
    assertEquals(OrderStatus.CANCELLED, service.getOrder(id).getStatus());
    assertEquals(new WarehouseService.StockLevel(2, "Стул", 120, 0, 120), chair());
  }

  @ParameterizedTest @ValueSource(strings = {"reserve", "cancel", "ship"})
  void repeatedAction(String action) {
    int id = order(12);
    Runnable operation;
    if (action.equals("cancel")) {
      operation = () -> service.cancelOrder(id);
    } else {
      service.reserveOrder(id);
      operation = action.equals("ship")
          ? () -> service.shipOrder(id) : () -> service.reserveOrder(id);
    }
    if (!action.equals("reserve")) { operation.run(); }
    var before = chair();
    var status = service.getOrder(id).getStatus();
    var exception = assertThrows(InvalidStatusTransitionException.class, operation::run);
    assertTrue(exception.getMessage().contains("текущий"));
    assertEquals(before, chair());
    assertEquals(status, service.getOrder(id).getStatus());
  }

  @Test void duplicate() {
    assertThrows(InvalidOrderException.class, () -> service.createOrder(1,
        List.of(new OrderItem(2, 1), new OrderItem(2, 2))));
    int id = order(12);
    assertEquals(1, id); // Неудачное создание полностью откатилось.
    assertThrows(InvalidOrderException.class, () -> service.addOrderItem(id, 2, 1));
    assertEquals(12, service.getOrder(id).getTotalQuantity());
  }

  @Test void pricePreserved() {
    int id = order(12);
    service.updateOrderItem(id, 2, 12, 100L);
    service.updateOrderItem(id, 2, 13);
    assertEquals(100L, service.getOrder(id).getItems().get(2).getUnitPriceKopecks());
    assertEquals(1235L, service.calculateOrderTotal(id));
  }

  @Test void emptyDraft() {
    assertThrows(InvalidOrderException.class, () -> service.createOrder(1, List.of()));
    int id = order(12);
    service.removeOrderItem(id, 2);
    assertThrows(InvalidOrderException.class, () -> service.reserveOrder(id));
    assertTrue(service.getOrder(id).getItems().isEmpty());
    assertEquals(OrderStatus.DRAFT, service.getOrder(id).getStatus());
  }

  @Test void lowStockReport() {
    assertEquals(List.of(4, 3), service.generateLowStockReport(30).stream()
        .map(WarehouseService.StockLevel::productId).toList());
    assertTrue(service.generateLowStockReport(0).isEmpty());
  }

  @Test void connectionRecovery() {
    int id = order(121);
    assertThrows(InsufficientStockException.class, () -> service.reserveOrder(id));
    service.receiveStock(2, 1, 1);
    service.reserveOrder(id);
    assertEquals(0, service.getAvailableStock(2));
  }

  @Test void roundHalfUp() {
    int id = order(10);
    service.updateOrderItem(id, 2, 10, 1L);
    assertEquals(10L, service.calculateOrderTotal(id));
  }

  @ParameterizedTest
  @ValueSource(strings = {"RESERVED", "SHIPPED", "CANCELLED"})
  void lockedOrder(String state) {
    int id = order(12);
    if (!state.equals("CANCELLED")) {
      service.reserveOrder(id);
    }
    if (state.equals("SHIPPED")) {
      service.shipOrder(id);
    } else if (state.equals("CANCELLED")) {
      service.cancelOrder(id);
    }
    var before = service.getOrder(id).getItems();
    assertThrows(InvalidStatusTransitionException.class,
        () -> service.addOrderItem(id, 1, 1));
    assertThrows(InvalidStatusTransitionException.class,
        () -> service.updateOrderItem(id, 2, 1));
    assertThrows(InvalidStatusTransitionException.class,
        () -> service.removeOrderItem(id, 2));
    var after = service.getOrder(id);
    assertEquals(OrderStatus.valueOf(state), after.getStatus());
    assertEquals(before.keySet(), after.getItems().keySet());
    assertEquals(12, after.getTotalQuantity());
    assertEquals(320000, after.getItems().get(2).getUnitPriceKopecks());
  }

  @Test void catalogPriceSnapshot() {
    int existing = order(1);
    service.updateProductPrice(2, 333333L);
    int fresh = order(1);
    assertEquals(320000L, service.calculateOrderTotal(existing));
    assertEquals(333333L, service.calculateOrderTotal(fresh));
  }

  @Test void multiplePositionsAndImmutability() {
    int id = service.createOrder(1, List.of(new OrderItem(1, 5), new OrderItem(2, 5)));
    assertEquals(5557500L, service.calculateOrderTotal(id));
    service.reserveOrder(id);
    var before = service.generateLowStockReport(Integer.MAX_VALUE);
    assertThrows(InvalidStatusTransitionException.class,
        () -> service.updateOrderItem(id, 2, 1));
    assertEquals(before, service.generateLowStockReport(Integer.MAX_VALUE));
    service.shipOrder(id);
    assertEquals(25, service.getAvailableStock(1));
    assertEquals(115, service.getAvailableStock(2));
  }
}
