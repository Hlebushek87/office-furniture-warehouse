-- Выполнять один раз после schema.sql в новой базе данных.
PRAGMA foreign_keys = ON;
BEGIN;

-- Четыре товара; например, 850000 копеек = 8500,00 рубля.
INSERT INTO products (product_id, sku, name, category, price_kopecks) VALUES
    (1, 'TABLE-001', 'Стол офисный', 'table', 850000),
    (2, 'CHAIR-001', 'Стул офисный', 'chair', 320000),
    (3, 'CABINET-001', 'Шкаф для документов', 'cabinet', 1450000),
    (4, 'PEDESTAL-001', 'Тумба подкатная', 'pedestal', 560000);

-- Два условных клиента.
INSERT INTO customers (customer_id, name) VALUES
    (1, 'Учебный клиент А'),
    (2, 'Учебный клиент Б');

-- Один условный поставщик.
INSERT INTO suppliers (supplier_id, name) VALUES
    (1, 'Учебный поставщик А');

-- Три приходные операции. Для тумбы начальный остаток равен нулю.
INSERT INTO stock_operations (
    operation_id, product_id, operation_type, quantity, supplier_id
) VALUES
    (1, 1, 'receipt', 30, 1),
    (2, 2, 'receipt', 120, 1),
    (3, 3, 'receipt', 15, 1);

COMMIT;
