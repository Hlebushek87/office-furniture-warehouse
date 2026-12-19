package warehouse;

public final class Pedestal extends Product {
  public Pedestal(int id, String sku, String name, long price) {
    super(id, sku, name, "pedestal", price);
  }

  @Override
  public String getCategoryDescription() {
    return "Тумба";
  }
}
