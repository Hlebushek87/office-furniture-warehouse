package warehouse;

public final class Cabinet extends Product {
  private int shelfCount;
  public Cabinet(int id, String sku, String name, long price, int shelfCount) {
    super(id, sku, name, "cabinet", price);
    setShelfCount(shelfCount);
  }
  public int getShelfCount() { return shelfCount; }
  public void setShelfCount(int value) {
    if (value < 0) { throw new IllegalArgumentException("Число полок не может быть отрицательным"); }
    shelfCount = value;
  }
  @Override public String getCategoryDescription() { return "Шкаф; полок: " + shelfCount; }
}
