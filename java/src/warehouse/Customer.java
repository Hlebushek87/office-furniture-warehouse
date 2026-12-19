package warehouse;

public final class Customer {
  private final int id;
  private final String name;
  public Customer(int id, String name) {
    if (id <= 0 || name == null || name.isBlank()) {
      throw new IllegalArgumentException("Некорректные реквизиты клиента");
    }
    this.id = id;
    this.name = name;
  }
  public int getId() { return id; }
  public String getName() { return name; }
}
