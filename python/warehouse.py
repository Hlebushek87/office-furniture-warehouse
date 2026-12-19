"""Процедурный учёт склада; деньги и возвращаемые суммы — в копейках."""

import argparse
from contextlib import contextmanager
from pathlib import Path
import shlex
import sqlite3


SQL_DIR = Path(__file__).resolve().parent.parent / "sql"
CATEGORIES = ("table", "chair", "cabinet", "pedestal")
TABLES = (
    "products", "customers", "suppliers", "orders",
    "order_items", "stock_operations",
)


def connect_db(path):
    """Вернуть соединение; транзакциями управляют функции этого модуля."""
    if sqlite3.sqlite_version_info < (3, 37, 0):
        raise RuntimeError("Требуется SQLite 3.37.0 или новее")
    conn = sqlite3.connect(path, isolation_level=None, timeout=5.0)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA foreign_keys = ON")
    return conn


@contextmanager
def _transaction(conn):
    """Откатить всю операцию при ошибке; вложенные транзакции запрещены."""
    if conn.in_transaction:
        raise sqlite3.ProgrammingError("Сначала завершите внешнюю транзакцию")
    try:
        conn.execute("BEGIN IMMEDIATE")
        yield
        conn.commit()
    except sqlite3.IntegrityError as exc:
        conn.rollback()
        raise ValueError(f"Нарушено ограничение базы данных: {exc}") from exc
    except BaseException:
        conn.rollback()
        raise


def _run_sql_file(conn, filename):
    """Выполнить принятый SQL-файл внутри уже открытой транзакции."""
    # executescript не используется: он может выполнить неявный COMMIT.
    # Убираем только обёртку транзакции и PRAGMA из файлов этапа 1.
    wrappers = {"BEGIN;", "COMMIT;", "PRAGMA FOREIGN_KEYS = ON;"}
    statement = ""
    for line in (SQL_DIR / filename).read_text(encoding="utf-8").splitlines():
        if line.lstrip().startswith("--") or line.strip().upper() in wrappers:
            continue
        statement += line + "\n"
        if sqlite3.complete_statement(statement):
            conn.execute(statement)
            statement = ""
    if statement.strip():
        raise ValueError(f"Незавершённая SQL-команда в {filename}")


def init_db(conn):
    """Создать схему в новой БД или проверить наличие объектов."""
    with _transaction(conn):
        existing = {tuple(row) for row in conn.execute(
            "SELECT type, name FROM sqlite_schema "
            "WHERE type IN ('table', 'view') AND name NOT LIKE 'sqlite_%'"
        )}
        required = {("table", name) for name in TABLES}
        required.add(("view", "stock_balances"))
        if not existing:
            _run_sql_file(conn, "schema.sql")
        elif not required <= existing:
            raise ValueError("Схема неполная: требуется sql/schema.sql")


def seed_db(conn):
    """Заполнить только пустую БД; при повторном вызове — ValueError."""
    with _transaction(conn):
        for table in TABLES:
            # Имена таблиц берутся из константы.
            if conn.execute(f"SELECT 1 FROM {table} LIMIT 1").fetchone():
                raise ValueError("Для загрузки данных нужна пустая БД")
        _run_sql_file(conn, "seed.sql")


def _integer(value, label, minimum=1, maximum=2**63 - 1):
    """Проверить целое число; bool и дробные значения не допускаются."""
    if type(value) is not int or not minimum <= value <= maximum:
        raise ValueError(
            f"{label}: требуется целое число от {minimum} до {maximum}"
        )


def _existing(conn, table, key, value):
    """Внутренняя функция: table и key задаются только самим модулем."""
    _integer(value, key)
    row = conn.execute(
        f"SELECT * FROM {table} WHERE {key} = ?", (value,)
    ).fetchone()
    if row is None:
        raise ValueError(f"Запись {table} с {key}={value} не найдена")
    return row


def _require_status(conn, order_id, allowed, action):
    order = _existing(conn, "orders", "order_id", order_id)
    if order["status"] not in allowed:
        raise ValueError(
            f"Нельзя {action} заказ {order_id}: ожидался статус "
            f"{' или '.join(allowed)}, текущий — {order['status']}"
        )


def _items(conn, order_id):
    return conn.execute(
        "SELECT product_id, quantity, unit_price_kopecks FROM order_items "
        "WHERE order_id = ? ORDER BY product_id", (order_id,)
    ).fetchall()


def _stock(conn, product_id):
    _integer(product_id, "product_id")
    row = conn.execute(
        "SELECT * FROM stock_balances WHERE product_id = ?", (product_id,)
    ).fetchone()
    if row is None:
        raise ValueError(f"Товар {product_id} не найден")
    return row


def _check_stock(conn, items, own_reserve=False):
    """Проверить остатки через представление; вызывать внутри транзакции."""
    for item in items:
        product_id, quantity = item["product_id"], item["quantity"]
        stock = _stock(conn, product_id)
        available = stock["available_quantity"]
        # Свой резерв включён в reserved_quantity и принадлежит этому заказу.
        if own_reserve:
            available += quantity
        if available < quantity:
            raise ValueError(
                f"Недостаточно товара {product_id}: требуется {quantity}, "
                f"доступно {'с учётом своего резерва ' if own_reserve else ''}"
                f"{available}"
            )


def add_product(conn, sku, name, category, price_kopecks):
    """Добавить товар и вернуть product_id."""
    with _transaction(conn):
        for value, label in ((sku, "Артикул"), (name, "Название")):
            if not isinstance(value, str) or not value.strip():
                raise ValueError(f"{label} не может быть пустым")
        if category not in CATEGORIES:
            raise ValueError("Категория: table, chair, cabinet или pedestal")
        _integer(price_kopecks, "Цена в копейках", minimum=0)
        existing = conn.execute(
            "SELECT 1 FROM products WHERE sku = ?", (sku,)
        ).fetchone()
        if existing:
            raise ValueError(f"Артикул {sku} уже существует")
        return conn.execute(
            "INSERT INTO products (sku, name, category, price_kopecks) "
            "VALUES (?, ?, ?, ?)", (sku, name, category, price_kopecks)
        ).lastrowid


def update_product_price(conn, product_id, price_kopecks):
    """Изменить цену каталога, сохранив цены существующих позиций."""
    with _transaction(conn):
        _integer(price_kopecks, "Цена в копейках", minimum=0)
        _existing(conn, "products", "product_id", product_id)
        conn.execute(
            "UPDATE products SET price_kopecks = ? WHERE product_id = ?",
            (price_kopecks, product_id),
        )


def receive_stock(conn, product_id, quantity, supplier_id):
    """Оформить приход и вернуть operation_id."""
    with _transaction(conn):
        _integer(quantity, "Количество")
        _existing(conn, "products", "product_id", product_id)
        _existing(conn, "suppliers", "supplier_id", supplier_id)
        return conn.execute(
            "INSERT INTO stock_operations "
            "(product_id, operation_type, quantity, supplier_id) "
            "VALUES (?, 'receipt', ?, ?)", (product_id, quantity, supplier_id)
        ).lastrowid


def get_available_stock(conn, product_id):
    """Вернуть int; неизвестный товар — ValueError, а не нулевой остаток."""
    with _transaction(conn):
        return _stock(conn, product_id)["available_quantity"]


def calculate_discount(total_quantity):
    """Вернуть процент скидки; для нулевого количества — 0."""
    if type(total_quantity) is not int or total_quantity < 0:
        raise ValueError("Общее количество должно быть целым неотрицательным")
    for threshold, percent in ((100, 15), (50, 10), (10, 5)):
        if total_quantity >= threshold:
            return percent
    return 0


def calculate_order_total(conn, order_id):
    """Вернуть итог в целых копейках; для пустого заказа — 0."""
    with _transaction(conn):
        _existing(conn, "orders", "order_id", order_id)
        items = _items(conn, order_id)
        quantity = sum(item["quantity"] for item in items)
        subtotal = sum(item["quantity"] * item["unit_price_kopecks"]
                       for item in items)
        # Скидка применяется к общей сумме. Числитель измеряется в сотых
        # долях копейки; +50 перед //100 даёт округление половины вверх.
        return (subtotal * (100 - calculate_discount(quantity)) + 50) // 100


def _insert_item(conn, order_id, product_id, quantity):
    _integer(quantity, "Количество")
    product = _existing(conn, "products", "product_id", product_id)
    if conn.execute(
        "SELECT 1 FROM order_items WHERE order_id = ? AND product_id = ?",
        (order_id, product_id)
    ).fetchone():
        raise ValueError(
            f"Товар {product_id} уже есть в заказе {order_id}; "
            "используйте update_order_item"
        )
    conn.execute(
        "INSERT INTO order_items "
        "(order_id, product_id, quantity, unit_price_kopecks) "
        "VALUES (?, ?, ?, ?)",
        (order_id, product_id, quantity, product["price_kopecks"])
    )


def create_order(conn, customer_id, items):
    """Создать непустой draft из списка пар и вернуть order_id."""
    with _transaction(conn):
        _existing(conn, "customers", "customer_id", customer_id)
        if not isinstance(items, list) or not items:
            raise ValueError("Нужен непустой список позиций")
        order_id = conn.execute(
            "INSERT INTO orders (customer_id) VALUES (?)", (customer_id,)
        ).lastrowid
        for item in items:
            if not isinstance(item, (list, tuple)) or len(item) != 2:
                raise ValueError("Позиция: пара (product_id, quantity)")
            _insert_item(conn, order_id, item[0], item[1])
        return order_id


def add_order_item(conn, order_id, product_id, quantity):
    """Добавить новую позицию в draft. Вернуть None."""
    with _transaction(conn):
        _require_status(conn, order_id, ("draft",), "изменить")
        _insert_item(conn, order_id, product_id, quantity)


def update_order_item(conn, order_id, product_id, quantity,
                      unit_price_kopecks=None):
    """Изменить позицию draft; None сохраняет её прежнюю цену. Вернуть None."""
    with _transaction(conn):
        _require_status(conn, order_id, ("draft",), "изменить")
        _integer(product_id, "product_id")
        _integer(quantity, "Количество")
        if unit_price_kopecks is not None:
            _integer(unit_price_kopecks, "Цена в копейках", minimum=0)
        cursor = conn.execute(
            "UPDATE order_items SET quantity = ?, "
            "unit_price_kopecks = COALESCE(?, unit_price_kopecks) "
            "WHERE order_id = ? AND product_id = ?",
            (quantity, unit_price_kopecks, order_id, product_id)
        )
        if cursor.rowcount == 0:
            raise ValueError(
                f"Товар {product_id} отсутствует в заказе {order_id}"
            )


def remove_order_item(conn, order_id, product_id):
    """Удалить позицию draft, включая последнюю. Вернуть None."""
    with _transaction(conn):
        _require_status(conn, order_id, ("draft",), "изменить")
        _integer(product_id, "product_id")
        cursor = conn.execute(
            "DELETE FROM order_items WHERE order_id = ? AND product_id = ?",
            (order_id, product_id)
        )
        if cursor.rowcount == 0:
            raise ValueError(
                f"Товар {product_id} отсутствует в заказе {order_id}"
            )


def reserve_order(conn, order_id):
    """Зарезервировать весь draft. Вернуть None."""
    with _transaction(conn):
        _require_status(conn, order_id, ("draft",), "зарезервировать")
        items = _items(conn, order_id)
        if not items:
            raise ValueError("Нельзя зарезервировать пустой заказ")
        _check_stock(conn, items)
        conn.execute(
            "UPDATE orders SET status = 'reserved' WHERE order_id = ?",
            (order_id,),
        )


def cancel_order(conn, order_id):
    """Отменить draft или reserved. Вернуть None."""
    with _transaction(conn):
        _require_status(conn, order_id, ("draft", "reserved"), "отменить")
        conn.execute(
            "UPDATE orders SET status = 'cancelled' WHERE order_id = ?",
            (order_id,),
        )


def ship_order(conn, order_id):
    """Списать все позиции и завершить reserved одной транзакцией."""
    with _transaction(conn):
        _require_status(conn, order_id, ("reserved",), "отгрузить")
        items = _items(conn, order_id)
        if not items:
            raise ValueError("Нельзя отгрузить пустой заказ")
        _check_stock(conn, items, own_reserve=True)
        for item in items:
            conn.execute(
                "INSERT INTO stock_operations "
                "(product_id, operation_type, quantity, order_id) "
                "VALUES (?, 'shipment', ?, ?)",
                (item["product_id"], item["quantity"], order_id)
            )
        conn.execute("UPDATE orders SET status = 'shipped' WHERE order_id = ?",
                     (order_id,))


def generate_low_stock_report(conn, threshold):
    """Вернуть словари товаров с остатком строго ниже порога."""
    with _transaction(conn):
        _integer(threshold, "Порог", minimum=0)
        rows = conn.execute(
            "SELECT p.product_id, p.sku, p.name, b.physical_quantity, "
            "b.reserved_quantity, b.available_quantity "
            "FROM products AS p JOIN stock_balances AS b "
            "ON b.product_id = p.product_id "
            "WHERE b.available_quantity < ? "
            "ORDER BY b.available_quantity, p.product_id",
            (threshold,)
        ).fetchall()
        return [dict(row) for row in rows]


def _money(kopecks):
    return f"{kopecks // 100},{kopecks % 100:02d} руб."


def _demo(conn):
    """Демонстрация требует пустой БД, созданной init_db."""
    seed_db(conn)
    print(f"Стульев после seed: {get_available_stock(conn, 2)}")
    receive_stock(conn, 2, 20, 1)
    print(f"Приход 20 стульев: доступно {get_available_stock(conn, 2)}")
    order_id = create_order(conn, 1, [(2, 12)])
    print(f"Заказ {order_id}: 12 стульев, скидка {calculate_discount(12)}%, "
          f"итог {_money(calculate_order_total(conn, order_id))}")
    reserve_order(conn, order_id)
    print(f"Резерв: доступно {get_available_stock(conn, 2)}")
    ship_order(conn, order_id)
    print(f"Отгрузка: заказ shipped, доступно {get_available_stock(conn, 2)}")
    bad_order = create_order(conn, 1, [(2, 129)])
    before = get_available_stock(conn, 2)
    try:
        reserve_order(conn, bad_order)
    except ValueError as exc:
        print(f"Ошибка: {exc}")
    with _transaction(conn):
        status = _existing(conn, "orders", "order_id", bad_order)["status"]
    print(f"Заказ {bad_order}: {status}; доступно до/после попытки: "
          f"{before}/{get_available_stock(conn, 2)}")


def main():
    """Запустить меню; --demo выполняет воспроизводимый сценарий без ввода."""
    parser = argparse.ArgumentParser(description="Оптовая торговля мебелью")
    parser.add_argument("database", nargs="?", default="warehouse.db")
    parser.add_argument("--demo", action="store_true")
    args = parser.parse_args()
    conn = connect_db(args.database)
    # В таблице команд хранятся функции и преобразователи аргументов.
    commands = {
        "seed": (seed_db, ()),
        "product": (add_product, (str, str, str, int)),
        "receive": (receive_stock, (int, int, int)),
        "add": (add_order_item, (int, int, int)),
        "update": (update_order_item, (int, int, int, int)),
        "remove": (remove_order_item, (int, int)),
        "reserve": (reserve_order, (int,)),
        "cancel": (cancel_order, (int,)),
        "ship": (ship_order, (int,)),
        "total": (calculate_order_total, (int,)),
        "stock": (get_available_stock, (int,)),
        "report": (generate_low_stock_report, (int,)),
    }
    menu = """Команды (идентификаторы и числа вводятся без скобок):
seed                                  — начальные данные, только для пустой БД
product АРТИКУЛ "НАЗВАНИЕ" КАТЕГОРИЯ ЦЕНА_КОП
receive ТОВАР КОЛИЧЕСТВО ПОСТАВЩИК     — приход
order КЛИЕНТ ТОВАР:КОЛИЧЕСТВО [...]   — создать заказ
add ЗАКАЗ ТОВАР КОЛИЧЕСТВО            — добавить позицию
update ЗАКАЗ ТОВАР КОЛИЧЕСТВО [ЦЕНА_КОП]
remove ЗАКАЗ ТОВАР                     — удалить позицию
reserve ЗАКАЗ / cancel ЗАКАЗ / ship ЗАКАЗ
total ЗАКАЗ / stock ТОВАР / report ПОРОГ
demo — полный сценарий для пустой БД; help — меню; exit — выход"""
    try:
        init_db(conn)
        if args.demo:
            _demo(conn)
            return
        print(menu)
        while True:
            try:
                parts = shlex.split(input("> "))
                if not parts:
                    continue
                command, *values = parts
                if command == "exit":
                    break
                if command == "help":
                    print(menu)
                    continue
                if command == "demo":
                    if values:
                        raise ValueError("Команда demo не принимает аргументы")
                    _demo(conn)
                    continue
                if command == "order":
                    if len(values) < 2:
                        raise ValueError(
                            "Формат: order КЛИЕНТ ТОВАР:КОЛИЧЕСТВО [...]"
                        )
                    items = [tuple(int(n) for n in value.split(":"))
                             for value in values[1:]]
                    result = create_order(conn, int(values[0]), items)
                else:
                    if command not in commands:
                        raise ValueError("Неизвестная команда; введите help")
                    function, converters = commands[command]
                    if command == "update" and len(values) == 3:
                        converters = converters[:3]
                    if len(values) != len(converters):
                        raise ValueError(
                            "Неверное число аргументов. Введите help"
                        )
                    arguments = [
                        convert(value)
                        for convert, value in zip(converters, values)
                    ]
                    result = function(conn, *arguments)
                if command == "total":
                    print(_money(result))
                elif command == "report":
                    for row in result:
                        print(f"{row['product_id']}: {row['name']}; "
                              f"доступно {row['available_quantity']} шт")
                    if not result:
                        print("Товаров ниже порога нет")
                else:
                    print("Готово" if result is None else result)
            except (ValueError, sqlite3.Error) as exc:
                print(f"Ошибка: {exc}")
    except (ValueError, sqlite3.Error, OSError) as exc:
        print(f"Ошибка: {exc}")
        raise SystemExit(1) from exc
    except (EOFError, KeyboardInterrupt):
        print("\nРабота завершена")
    finally:
        conn.close()


if __name__ == "__main__":
    main()
