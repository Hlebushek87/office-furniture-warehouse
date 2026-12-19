package warehouse;

public final class OrderItem {
  private final int productId;
  private final int quantity;
  private final long unitPriceKopecks;

  public OrderItem(int productId, int quantity) { this(productId, quantity, 0); }
  public OrderItem(int productId, int quantity, long price) {
    if (productId <= 0 || quantity <= 0 || price < 0) {
      throw new InvalidOrderException("Позиция: ID и количество > 0, цена >= 0");
    }
    this.productId = productId;
    this.quantity = quantity;
    this.unitPriceKopecks = price;
  }
  public int getProductId() { return productId; }
  public int getQuantity() { return quantity; }
  public long getUnitPriceKopecks() { return unitPriceKopecks; }
}
