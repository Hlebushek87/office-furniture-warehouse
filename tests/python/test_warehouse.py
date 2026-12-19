import importlib.util
from pathlib import Path

import pytest


ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location(
    "warehouse", ROOT / "python/warehouse.py"
)
w = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(w)


@pytest.fixture
def conn():
    connection = w.connect_db(":memory:")
    w.init_db(connection)
    w.seed_db(connection)
    yield connection
    connection.close()


def balances(conn):
    return [tuple(row) for row in conn.execute(
        "SELECT * FROM stock_balances ORDER BY product_id")]


def snapshot(conn):
    return tuple(conn.iterdump())


def order(conn, quantity=12):
    return w.create_order(conn, 1, [(2, quantity)])


def test_receipt(conn):
    w.receive_stock(conn, 2, 20, 1)
    assert w.get_available_stock(conn, 2) == 140


def test_insufficient_stock(conn):
    oid = order(conn, 121)
    before = snapshot(conn)
    with pytest.raises(ValueError, match="Недостаточно"):
        w.reserve_order(conn, oid)
    assert snapshot(conn) == before


@pytest.mark.parametrize("quantity,percent", [
    (9, 0), (10, 5), (49, 5), (50, 10), (99, 10), (100, 15)])
def test_discount(quantity, percent):
    assert w.calculate_discount(quantity) == percent


def test_reserve(conn):
    oid = order(conn)
    assert w.get_available_stock(conn, 2) == 120
    w.reserve_order(conn, oid)
    assert balances(conn)[1] == (2, 120, 12, 108)


def test_ship(conn):
    oid = order(conn, 120)
    w.reserve_order(conn, oid)
    w.ship_order(conn, oid)
    assert balances(conn)[1] == (2, 0, 0, 0)
    assert conn.execute("SELECT status FROM orders").fetchone()[0] == "shipped"
    assert tuple(conn.execute(
        "SELECT quantity,order_id FROM stock_operations "
        "WHERE operation_type='shipment'").fetchone()) == (120, oid)


@pytest.mark.parametrize("reserved", [False, True])
def test_cancel(conn, reserved):
    oid = order(conn)
    if reserved:
        w.reserve_order(conn, oid)
    w.cancel_order(conn, oid)
    assert balances(conn)[1] == (2, 120, 0, 120)
    status = conn.execute("SELECT status FROM orders").fetchone()[0]
    assert status == "cancelled"


@pytest.mark.parametrize("action", ["reserve", "cancel", "ship"])
def test_repeated_action(conn, action):
    oid = order(conn)
    if action in ("reserve", "ship"):
        w.reserve_order(conn, oid)
    function = getattr(w, action + "_order")
    if action != "reserve":
        function(conn, oid)
    before = snapshot(conn)
    with pytest.raises(ValueError, match="текущий"):
        function(conn, oid)
    assert snapshot(conn) == before


def test_duplicate(conn):
    before = snapshot(conn)
    with pytest.raises(ValueError, match="уже есть"):
        w.create_order(conn, 1, [(2, 1), (2, 2)])
    assert snapshot(conn) == before
    oid = order(conn)
    before = snapshot(conn)
    with pytest.raises(ValueError, match="уже есть"):
        w.add_order_item(conn, oid, 2, 1)
    assert snapshot(conn) == before


def test_price_preserved(conn):
    oid = order(conn)
    w.update_order_item(conn, oid, 2, 12, 100)
    w.update_order_item(conn, oid, 2, 13)
    price = conn.execute("SELECT unit_price_kopecks FROM order_items")
    assert price.fetchone()[0] == 100
    assert w.calculate_order_total(conn, oid) == 1235


def test_empty_draft(conn):
    with pytest.raises(ValueError):
        w.create_order(conn, 1, [])
    oid = order(conn)
    w.remove_order_item(conn, oid, 2)
    before = snapshot(conn)
    with pytest.raises(ValueError, match="пустой"):
        w.reserve_order(conn, oid)
    assert snapshot(conn) == before


def test_low_stock_report(conn):
    report = w.generate_low_stock_report(conn, 30)
    assert {row["product_id"] for row in report} == {3, 4}
    assert w.generate_low_stock_report(conn, 0) == []


def test_connection_recovery(conn):
    oid = order(conn, 121)
    with pytest.raises(ValueError):
        w.reserve_order(conn, oid)
    assert conn.in_transaction is False
    w.receive_stock(conn, 2, 1, 1)
    w.reserve_order(conn, oid)
    assert conn.in_transaction is False
    assert w.get_available_stock(conn, 2) == 0


def test_round_half_up(conn):
    oid = order(conn, 10)
    w.update_order_item(conn, oid, 2, 10, 1)
    assert w.calculate_order_total(conn, oid) == 10


@pytest.mark.parametrize("state", ["reserved", "shipped", "cancelled"])
def test_locked_order(conn, state):
    oid = order(conn)
    if state in ("reserved", "shipped"):
        w.reserve_order(conn, oid)
    if state == "shipped":
        w.ship_order(conn, oid)
    elif state == "cancelled":
        w.cancel_order(conn, oid)

    before = snapshot(conn)
    for action, args in (
        (w.add_order_item, (1, 1)),
        (w.update_order_item, (2, 1)),
        (w.remove_order_item, (2,)),
    ):
        with pytest.raises(ValueError, match=state):
            action(conn, oid, *args)
        assert snapshot(conn) == before


def test_catalog_price_snapshot(conn):
    existing = order(conn, 1)
    w.update_product_price(conn, 2, 333333)
    fresh = order(conn, 1)
    assert w.calculate_order_total(conn, existing) == 320000
    assert w.calculate_order_total(conn, fresh) == 333333


def test_multiple_positions_and_immutability(conn):
    oid = w.create_order(conn, 1, [(1, 5), (2, 5)])
    assert w.calculate_order_total(conn, oid) == 5557500
    w.reserve_order(conn, oid)
    before = snapshot(conn)
    with pytest.raises(ValueError):
        w.update_order_item(conn, oid, 2, 1)
    assert snapshot(conn) == before
    w.ship_order(conn, oid)
    assert balances(conn)[:2] == [(1, 25, 0, 25), (2, 115, 0, 115)]
