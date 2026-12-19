package warehouse;

public final class Supplier {
  private final int id;
  private final String name;
  public Supplier(int id, String name) {
    if (id <= 0 || name == null || name.isBlank()) {
      throw new IllegalArgumentException("Некорректные реквизиты поставщика");
    }
    this.id = id;
    this.name = name;
  }
  public int getId() { return id; }
  public String getName() { return name; }
}
