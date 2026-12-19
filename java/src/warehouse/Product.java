package warehouse;

public abstract class Product {
  private int id;
  private final String sku;
  private final String name;
  private final String category;
  private long priceKopecks;

  // Дополнительные поля наследников существуют только в объектах демонстрации.
  // В БД сохраняются исключительно поля принятой таблицы products.
  protected Product(int id, String sku, String name, String category, long price) {
    if (id < 0 || sku == null || sku.isBlank() || name == null || name.isBlank()) {
      throw new IllegalArgumentException("Некорректные реквизиты товара");
    }
    this.id = id;
    this.sku = sku;
    this.name = name;
    this.category = category;
    setPriceKopecks(price);
  }

  public int getId() { return id; }
  public String getSku() { return sku; }
  public String getName() { return name; }
  public String getCategory() { return category; }
  public long getPriceKopecks() { return priceKopecks; }
  public void setPriceKopecks(long price) {
    if (price < 0) { throw new IllegalArgumentException("Цена не может быть отрицательной"); }
    priceKopecks = price;
  }
  // Назначает ID только сервис после успешного COMMIT.
  void setId(int value) { id = value; }
  public abstract String getCategoryDescription();
}
