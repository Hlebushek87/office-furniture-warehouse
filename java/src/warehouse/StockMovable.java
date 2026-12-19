package warehouse;

public interface StockMovable {
  void reserve(int qty);
  void ship(int qty);
}
