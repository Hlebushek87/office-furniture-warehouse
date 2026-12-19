package warehouse;

import java.util.Locale;

public enum OrderStatus {
  DRAFT, RESERVED, SHIPPED, CANCELLED;

  public String toDatabase() { return name().toLowerCase(Locale.ROOT); }
  public static OrderStatus fromDatabase(String value) {
    return valueOf(value.toUpperCase(Locale.ROOT));
  }
}
