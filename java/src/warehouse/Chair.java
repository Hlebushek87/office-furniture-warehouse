package warehouse;

public final class Chair extends Product {
  private String wheelType;
  public Chair(int id, String sku, String name, long price, String wheelType) {
    super(id, sku, name, "chair", price);
    setWheelType(wheelType);
  }
  public String getWheelType() { return wheelType; }
  public void setWheelType(String value) {
    if (value == null || value.isBlank()) { throw new IllegalArgumentException("Укажите тип колёс"); }
    wheelType = value;
  }
  @Override public String getCategoryDescription() { return "Стул; колёса: " + wheelType; }
}
