# Модель данных

| Сущность | Атрибуты | Ключи и связи |
|---|---|---|
| `products` | `product_id`, `sku`, `name`, `category`, `price_kopecks` | PK `product_id`, уникальный `sku`; 1:N к позициям и движениям |
| `customers` | `customer_id`, `name` | PK `customer_id`; 1:N к заказам |
| `suppliers` | `supplier_id`, `name` | PK `supplier_id`; 1:N к приходам |
| `orders` | `order_id`, `customer_id`, `created_at`, `status` | PK `order_id`, FK `customer_id`; 1:N к позициям |
| `order_items` | `order_id`, `product_id`, `quantity`, `unit_price_kopecks` | PK `(order_id, product_id)`, FK к заказу и товару; реализует M:N между товарами и заказами |
| `stock_operations` | `operation_id`, `product_id`, `operation_type`, `quantity`, `occurred_at`, `supplier_id`, `order_id` | PK `operation_id`, FK к товару и поставщику, составной FK `(order_id, product_id)` к списанной позиции, уникальная пара `(order_id, product_id)` |

Физическая модель определена в [schema.sql](../sql/schema.sql). Таблицы SQLite используют `STRICT`, идентификаторы, количества и цены хранятся как `INTEGER`, названия, статусы и время UTC как `TEXT`. Количество положительное, цена неотрицательная. Категории ограничены `table`, `chair`, `cabinet`, `pedestal`. Для `receipt` требуется поставщик, для `shipment` требуется позиция заказа. В каждом случае второе из полей `supplier_id` и `order_id` равно NULL. Уникальность пары допускает несколько приходов с NULL и одно списание позиции.

Остатки рассчитывает представление `stock_balances`. Движения и активные резервы агрегируются отдельно по товарам. Товар без операций и резервов виден с нулевыми остатками. Внешние ключи включаются на каждом соединении до начала транзакции. Допустимые переходы статусов и достаточность остатков контролирует приложение.

[seed.sql](../sql/seed.sql) содержит четыре категории, двух учебных клиентов, одного учебного поставщика и три прихода. Цена позиции фиксируется при добавлении и хранится независимо от цены каталога.
