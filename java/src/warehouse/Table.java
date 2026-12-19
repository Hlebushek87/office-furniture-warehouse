package warehouse;

public final class Table extends Product {
  private String material;
  public Table(int id, String sku, String name, long price, String material) {
    super(id, sku, name, "table", price);
    setMaterial(material);
  }
  public String getMaterial() { return material; }
  public void setMaterial(String value) {
    if (value == null || value.isBlank()) { throw new IllegalArgumentException("Укажите материал"); }
    material = value;
  }
  @Override public String getCategoryDescription() { return "Стол; материал: " + material; }
}
