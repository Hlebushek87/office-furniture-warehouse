-- Требуется SQLite 3.37.0 или новее для таблиц STRICT.
-- Включать внешние ключи в каждом соединении до начала транзакции.
PRAGMA foreign_keys = ON;

BEGIN;

-- Каталог товаров. Все цены хранятся в целых копейках, единица — штука.
CREATE TABLE products (
    product_id INTEGER PRIMARY KEY,
    sku TEXT NOT NULL UNIQUE CHECK (length(trim(sku)) > 0),
    name TEXT NOT NULL CHECK (length(trim(name)) > 0),
    category TEXT NOT NULL
        CHECK (category IN ('table', 'chair', 'cabinet', 'pedestal')),
    price_kopecks INTEGER NOT NULL CHECK (price_kopecks >= 0)
) STRICT;

-- Учебные наименования клиентов не содержат персональных данных.
CREATE TABLE customers (
    customer_id INTEGER PRIMARY KEY,
    name TEXT NOT NULL CHECK (length(trim(name)) > 0)
) STRICT;

-- Поставщик указывается в приходной операции, а не в карточке товара.
CREATE TABLE suppliers (
    supplier_id INTEGER PRIMARY KEY,
    name TEXT NOT NULL CHECK (length(trim(name)) > 0)
) STRICT;

-- Допустимые переходы статусов контролируются прикладной логикой.
CREATE TABLE orders (
    order_id INTEGER PRIMARY KEY,
    customer_id INTEGER NOT NULL,
    created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%SZ', 'now')),
    status TEXT NOT NULL DEFAULT 'draft'
        CHECK (status IN ('draft', 'reserved', 'shipped', 'cancelled')),
    FOREIGN KEY (customer_id) REFERENCES customers(customer_id)
        ON DELETE RESTRICT ON UPDATE RESTRICT
) STRICT;

-- Один товар встречается в заказе один раз.
-- Цена копируется из каталога при добавлении позиции и сохраняется в заказе.
CREATE TABLE order_items (
    order_id INTEGER NOT NULL,
    product_id INTEGER NOT NULL,
    quantity INTEGER NOT NULL CHECK (quantity > 0),
    unit_price_kopecks INTEGER NOT NULL CHECK (unit_price_kopecks >= 0),
    PRIMARY KEY (order_id, product_id),
    FOREIGN KEY (order_id) REFERENCES orders(order_id)
        ON DELETE RESTRICT ON UPDATE RESTRICT,
    FOREIGN KEY (product_id) REFERENCES products(product_id)
        ON DELETE RESTRICT ON UPDATE RESTRICT
) STRICT;

-- Журнал физических движений: приход или списание при отгрузке.
-- Резерв определяется по позициям заказов со статусом reserved.
CREATE TABLE stock_operations (
    operation_id INTEGER PRIMARY KEY,
    product_id INTEGER NOT NULL,
    operation_type TEXT NOT NULL
        CHECK (operation_type IN ('receipt', 'shipment')),
    quantity INTEGER NOT NULL CHECK (quantity > 0),
    occurred_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%SZ', 'now')),
    supplier_id INTEGER,
    order_id INTEGER,
    CHECK (
        (operation_type = 'receipt'
            AND supplier_id IS NOT NULL AND order_id IS NULL)
        OR
        (operation_type = 'shipment'
            AND supplier_id IS NULL AND order_id IS NOT NULL)
    ),
    -- Для каждой позиции заказа допускается только одно списание.
    -- Приходы не ограничены этим UNIQUE, поскольку order_id у них NULL.
    UNIQUE (order_id, product_id),
    FOREIGN KEY (product_id) REFERENCES products(product_id)
        ON DELETE RESTRICT ON UPDATE RESTRICT,
    FOREIGN KEY (supplier_id) REFERENCES suppliers(supplier_id)
        ON DELETE RESTRICT ON UPDATE RESTRICT,
    FOREIGN KEY (order_id, product_id)
        REFERENCES order_items(order_id, product_id)
        ON DELETE RESTRICT ON UPDATE RESTRICT
) STRICT;

CREATE INDEX idx_orders_customer ON orders(customer_id);
CREATE INDEX idx_order_items_product ON order_items(product_id);
CREATE INDEX idx_stock_operations_product ON stock_operations(product_id);
CREATE INDEX idx_stock_operations_supplier ON stock_operations(supplier_id);

-- Представление вычисляет остатки без отдельной таблицы их хранения.
-- Агрегации выполняются раздельно, чтобы соединение не умножало строки.
CREATE VIEW stock_balances AS
WITH physical AS (
    SELECT product_id,
           SUM(CASE WHEN operation_type = 'receipt'
                    THEN quantity ELSE -quantity END) AS quantity
    FROM stock_operations
    GROUP BY product_id
), reserved AS (
    SELECT oi.product_id, SUM(oi.quantity) AS quantity
    FROM order_items AS oi
    JOIN orders AS o ON o.order_id = oi.order_id
    WHERE o.status = 'reserved'
    GROUP BY oi.product_id
)
SELECT p.product_id,
       COALESCE(ph.quantity, 0) AS physical_quantity,
       COALESCE(r.quantity, 0) AS reserved_quantity,
       COALESCE(ph.quantity, 0) - COALESCE(r.quantity, 0)
           AS available_quantity
FROM products AS p
LEFT JOIN physical AS ph ON ph.product_id = p.product_id
LEFT JOIN reserved AS r ON r.product_id = p.product_id;

COMMIT;
