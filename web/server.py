"""Локальный веб-интерфейс учебного склада на стандартной библиотеке."""

import argparse
import json
import sqlite3
import sys
import tempfile
from contextlib import closing
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from urllib.parse import urlsplit

WEB = Path(__file__).resolve().parent
PROJECT = WEB.parent
sys.path.insert(0, str(PROJECT / "python"))
import warehouse

ASSETS = {
    "/": ("index.html", "text/html; charset=utf-8"),
    "/app.css": ("app.css", "text/css; charset=utf-8"),
    "/app.js": ("app.js", "text/javascript; charset=utf-8"),
}
ORDER_ACTIONS = {
    "reserve": warehouse.reserve_order,
    "ship": warehouse.ship_order,
    "cancel": warehouse.cancel_order,
}


def rows(conn, sql, args=()):
    return [dict(row) for row in conn.execute(sql, args)]


def dashboard(conn, demo):
    products = rows(conn, """
        SELECT p.*, b.physical_quantity, b.reserved_quantity, b.available_quantity
        FROM products AS p JOIN stock_balances AS b USING (product_id)
        ORDER BY p.product_id
    """)
    orders = rows(conn, """
        SELECT o.order_id, o.created_at, o.status, c.name AS customer
        FROM orders AS o JOIN customers AS c USING (customer_id)
        ORDER BY o.order_id DESC
    """)
    order_items = {}
    for item in rows(conn, """
        SELECT i.*, p.name FROM order_items i JOIN products p USING (product_id)
        ORDER BY i.product_id
    """):
        order_items.setdefault(item["order_id"], []).append(item)
    for order in orders:
        order_id = order["order_id"]
        order["items"] = order_items.get(order_id, [])
        quantity = sum(item["quantity"] for item in order["items"])
        order["quantity"] = quantity
        order["discount"] = warehouse.calculate_discount(quantity)
        order["total"] = warehouse.calculate_order_total(conn, order_id)
    return {
        "demo": demo,
        "products": products,
        "orders": orders,
        "customers": rows(conn, "SELECT * FROM customers ORDER BY name"),
        "suppliers": rows(conn, "SELECT * FROM suppliers ORDER BY name"),
        "movements": rows(conn, """
            SELECT s.operation_id, s.operation_type, s.quantity, s.occurred_at,
                   s.order_id, p.name
            FROM stock_operations s JOIN products p USING (product_id)
            ORDER BY s.operation_id DESC LIMIT 5
        """),
    }


def change(conn, endpoint, data):
    if endpoint == "/api/receipts":
        return {"id": warehouse.receive_stock(
            conn, data["product_id"], data["quantity"], data["supplier_id"]
        )}
    if endpoint == "/api/orders":
        return {"id": warehouse.create_order(conn, data["customer_id"], data["items"])}
    _, _, _, order_id, action = endpoint.split("/")
    ORDER_ACTIONS[action](conn, int(order_id))
    return {"id": int(order_id)}


class Handler(BaseHTTPRequestHandler):
    def send_content(self, status, content, media):
        self.send_response(status)
        self.send_header("Content-Type", media)
        self.send_header("Content-Length", str(len(content)))
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(content)

    def json(self, status, payload):
        encoded = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_content(status, encoded, "application/json; charset=utf-8")

    def do_GET(self):
        path = urlsplit(self.path).path
        if path in ASSETS:
            file, media = ASSETS[path]
            self.send_content(HTTPStatus.OK, (WEB / file).read_bytes(), media)
        elif path == "/api/state":
            with closing(warehouse.connect_db(self.server.database)) as conn:
                self.json(HTTPStatus.OK, dashboard(conn, self.server.demo))
        else:
            self.json(HTTPStatus.NOT_FOUND, {"error": "Страница не найдена"})

    def do_POST(self):
        path = urlsplit(self.path).path
        parts = path.split("/")
        order_action = (
            len(parts) == 5 and parts[:3] == ["", "api", "orders"]
            and parts[3].isascii() and parts[3].isdecimal() and parts[4] in ORDER_ACTIONS
        )
        if path not in ("/api/orders", "/api/receipts") and not order_action:
            self.json(HTTPStatus.NOT_FOUND, {"error": "Операция не найдена"})
            return
        if self.headers.get_content_type() != "application/json":
            self.json(HTTPStatus.UNSUPPORTED_MEDIA_TYPE, {"error": "Требуется JSON"})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 16384:
                raise ValueError("Недопустимый размер запроса")
            data = json.loads(self.rfile.read(length))
            if not isinstance(data, dict):
                raise ValueError("Запрос должен содержать объект JSON")
            with closing(warehouse.connect_db(self.server.database)) as conn:
                result = change(conn, path, data)
        except (json.JSONDecodeError, KeyError, UnicodeError):
            self.json(HTTPStatus.BAD_REQUEST, {"error": "Проверьте поля формы"})
        except ValueError as exc:
            self.json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
        except sqlite3.Error as exc:
            self.log_error("SQLite: %s", exc)
            self.json(HTTPStatus.INTERNAL_SERVER_ERROR, {"error": "Ошибка базы данных"})
        else:
            self.json(HTTPStatus.OK, result)


def serve(path, port, demo):
    with closing(warehouse.connect_db(path)) as conn:
        warehouse.init_db(conn)
        if demo:
            warehouse.seed_db(conn)
    with HTTPServer(("127.0.0.1", port), Handler) as server:
        server.database = path
        server.demo = demo
        print(f"Склад: http://127.0.0.1:{server.server_port}", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8000)
    parser.add_argument("--database", type=Path, help="Существующая база склада")
    args = parser.parse_args()
    if args.database is not None:
        if not args.database.is_file():
            parser.error("--database должен указывать на существующий файл")
        serve(args.database, args.port, demo=False)
    else:
        with tempfile.TemporaryDirectory(prefix="warehouse-web-") as directory:
            serve(Path(directory) / "demo.sqlite3", args.port, demo=True)


if __name__ == "__main__":
    main()
