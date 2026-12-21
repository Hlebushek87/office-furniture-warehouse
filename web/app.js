"use strict";

const paths = {
  warehouse: '<path d="M3 9 12 4l9 5v11H3z M8 20v-8h8v8 M8 15h8 M8 18h8"/>',
  overview: '<rect x="3" y="3" width="7" height="7" rx="1"/><rect x="14" y="3" width="7" height="7" rx="1"/><rect x="3" y="14" width="7" height="7" rx="1"/><rect x="14" y="14" width="7" height="7" rx="1"/>',
  box: '<path d="m3 7 9-4 9 4v10l-9 4-9-4z M3 7l9 4 9-4 M12 11v10 M7.5 5l9 4"/>',
  orders: '<rect x="5" y="5" width="14" height="16" rx="2"/><path d="M9 5V3h6v2 M9 10h6 M9 14h6 M9 18h4"/>',
  report: '<path d="M4 20h16 M6 16v-5 M12 16V4 M18 16V8"/>',
  plus: '<path d="M12 5v14 M5 12h14"/>',
  down: '<path d="M12 3v12 M7 10l5 5 5-5 M4 17v4h16v-4"/>',
  up: '<path d="M12 15V3 M7 8l5-5 5 5 M4 17v4h16v-4"/>',
  close: '<path d="m6 6 12 12 M18 6 6 18"/>',
  search: '<circle cx="10.5" cy="10.5" r="6"/><path d="m15 15 5 5"/>',
  check: '<circle cx="12" cy="12" r="9"/><path d="m8 12 3 3 5-6"/>',
  lock: '<rect x="5" y="10" width="14" height="11" rx="2"/><path d="M8 10V7a4 4 0 0 1 8 0v3 M12 14v3"/>',
  alert: '<path d="m12 4 9 16H3z M12 10v4 M12 17h.01"/>',
  table: '<path d="M3 8h18v4H3z M6 12v8 M18 12v8"/>',
  chair: '<path d="M7 13V6a3 3 0 0 1 3-3h4a3 3 0 0 1 3 3v7 M5 13h14v4H5z M8 17v4 M16 17v4"/>',
  cabinet: '<rect x="5" y="3" width="14" height="18" rx="1"/><path d="M12 3v18 M9 11v2 M15 11v2"/>',
  pedestal: '<rect x="5" y="5" width="14" height="14" rx="1"/><path d="M5 12h14 M10 8h4 M10 15h4 M8 19v2 M16 19v2"/>',
};
const labels = {
  overview: ["Обзор", "Обзор склада", "Остатки, резервы и движение офисной мебели."],
  stock: ["Остатки", "Товары на складе", "Физическое наличие и доступное количество по каждому товару."],
  orders: ["Заказы", "Оптовые заказы", "Создавайте черновики, резервируйте и отгружайте заказы."],
  report: ["Низкие остатки", "Низкие остатки", "Товары, доступное количество которых ниже заданного порога."],
};
const statuses = {draft: "Черновик", reserved: "В резерве", shipped: "Отгружен", cancelled: "Отменён"};
const number = new Intl.NumberFormat("ru-RU");
const currency = new Intl.NumberFormat("ru-RU", {style: "currency", currency: "RUB", minimumFractionDigits: 0});
const $ = (selector, root = document) => root.querySelector(selector);
const makeIcon = (name) => '<svg viewBox="0 0 24 24" aria-hidden="true">' + (paths[name] || paths.box) + '</svg>';
const esc = (value) => String(value).replace(/[&<>"']/g, (char) => (
  {"&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;"}[char]
));
const itemCount = (value) => number.format(value);
const money = (kopecks) => currency.format(kopecks / 100);
const view = $("#view");
let state;
let threshold = 20;
let query = "";
let statusFilter = "";
let noticeTimer;

function icons(root) {
  for (const element of root.querySelectorAll("[data-icon]")) {
    element.innerHTML = makeIcon(element.dataset.icon);
  }
}

async function request(path, data) {
  const options = data === undefined ? undefined : {
    method: "POST", headers: {"Content-Type": "application/json"}, body: JSON.stringify(data),
  };
  const response = await fetch(path, options);
  const payload = await response.json();
  if (!response.ok) throw new Error(payload.error || "Запрос не выполнен");
  return payload;
}

function notice(message, error = false) {
  const element = $("#notice");
  clearTimeout(noticeTimer);
  element.textContent = message;
  element.classList.toggle("error", error);
  element.setAttribute("role", error ? "alert" : "status");
  element.hidden = false;
  if (!error) noticeTimer = setTimeout(() => { element.hidden = true; }, 5500);
}

function activePage() {
  const hash = location.hash.slice(1);
  return Object.hasOwn(labels, hash) ? hash : "overview";
}

function empty(message) {
  return '<div class="empty">' + esc(message) + '</div>';
}

function metric(title, value, unit, symbol) {
  return '<article class="metric"><div class="metric-header">' + title
    + '<span class="metric-icon ' + (symbol === "alert" ? "warning-icon" : "")
    + '">' + makeIcon(symbol) + '</span></div><div class="metric-value">'
    + itemCount(value) + '<small>' + unit + '</small></div></article>';
}

function metrics() {
  const totals = (field) => state.products.reduce((sum, product) => sum + product[field], 0);
  return '<section class="metrics" aria-label="Основные показатели">'
    + metric("На складе", totals("physical_quantity"), "шт.", "box")
    + metric("Доступно", totals("available_quantity"), "шт.", "check")
    + metric("В резерве", totals("reserved_quantity"), "шт.", "lock")
    + metric("Ниже 20 шт.", state.products.filter((p) => p.available_quantity < 20).length, "поз.", "alert")
    + '</section>';
}

function availability(quantity) {
  if (quantity <= 0) return '<span class="badge badge-empty">Нет в наличии</span>';
  if (quantity < 20) return '<span class="badge badge-warning">Мало</span>';
  return '<span class="badge badge-good">В наличии</span>';
}

function productRows(products) {
  if (products.length === 0) {
    return '<tr><td class="empty" colspan="6">Товары не найдены.</td></tr>';
  }
  return products.map((p) =>
    '<tr><td><div class="product-cell"><span class="product-icon" aria-hidden="true">' + makeIcon(p.category)
    + '</span><div><span class="product-name">' + esc(p.name) + '</span><span class="sku">'
    + esc(p.sku) + '</span></div></div></td><td class="number">' + money(p.price_kopecks)
    + '</td><td class="number">' + itemCount(p.physical_quantity)
    + '</td><td class="number">' + itemCount(p.reserved_quantity)
    + '</td><td class="number available">' + itemCount(p.available_quantity)
    + '</td><td>' + availability(p.available_quantity) + '</td></tr>'
  ).join("");
}

function filteredProducts(page) {
  const pattern = query.trim().toLocaleLowerCase("ru");
  return state.products.filter((p) => (
    (page !== "report" || p.available_quantity < threshold)
    && (p.name + " " + p.sku).toLocaleLowerCase("ru").includes(pattern)
  ));
}

function productPanel(page) {
  const header = page === "report"
    ? '<div><h2>Товары ниже порога</h2><p id="report-count"></p></div><div class="panel-controls">'
      + '<label>Порог, шт.<input id="threshold" type="number" min="0" max="2147483647" value="' + threshold + '"></label></div>'
    : '<div><h2>Товары на складе</h2></div><label class="search">' + makeIcon("search")
      + '<input id="stock-search" type="search" aria-label="Поиск по названию или артикулу" placeholder="Поиск товара" value="' + esc(query) + '"></label>';
  return '<section class="panel"><div class="panel-header">' + header
    + '</div><div class="table-wrap"><table aria-label="Товары и остатки"><thead><tr>'
    + '<th>Товар</th><th class="number">Цена</th><th class="number">Физически</th><th class="number">Резерв</th>'
    + '<th class="number">Доступно</th><th>Наличие</th></tr></thead><tbody id="stock-body">'
    + productRows(filteredProducts(page)) + '</tbody></table></div></section>';
}

function movements() {
  const entries = state.movements.map((m) => {
    const incoming = m.operation_type === "receipt";
    return '<li><span class="activity-tag ' + (incoming ? "" : "shipment") + '">'
      + makeIcon(incoming ? "down" : "up") + '</span><div><span class="product-name">' + esc(m.name)
      + '</span><span class="detail">' + (incoming ? "Поступление" : "Отгрузка заказа № " + esc(m.order_id))
      + '</span></div><b>' + (incoming ? "+" : "−") + itemCount(m.quantity) + ' шт.</b></li>';
  }).join("");
  return '<section class="panel activity-panel"><div class="panel-header"><div><h2>Последние движения</h2>'
    + '<p>Приходы и отгрузки</p></div></div>'
    + (entries ? '<ul class="activity">' + entries + '</ul>' : empty("Пока нет движений."))
    + '<footer><a class="text-link" href="#orders">Открыть заказы →</a></footer></section>';
}

function actionButton(order, action, label) {
  const extra = action === "cancel" ? " button-danger" : "";
  return '<button class="button button-outline button-small' + extra + '" data-order="' + order.order_id
    + '" data-action="' + action + '" type="button">' + label + '</button>';
}

function ordersPanel() {
  const orders = state.orders.filter((order) => !statusFilter || order.status === statusFilter);
  const filters = Object.entries(statuses).map(([key, title]) =>
    '<option value="' + key + '"' + (key === statusFilter ? " selected" : "") + '>' + title + '</option>'
  ).join("");
  const header = '<div class="panel-header"><div><h2>Все заказы</h2></div>'
    + '<div class="panel-controls"><label>Статус<select id="order-status"><option value="">Все</option>'
    + filters + '</select></label></div></div>';
  if (orders.length === 0) {
    return '<section class="panel">' + header
      + empty(state.orders.length ? "Заказов с таким статусом нет." : "Заказов пока нет. Создайте первый черновик.") + '</section>';
  }
  const lines = orders.map((o) => {
    const items = o.items.map((item) => '<li>' + esc(item.name) + ' × ' + itemCount(item.quantity) + '</li>').join("");
    let actions = "";
    if (o.status === "draft") actions += actionButton(o, "reserve", "Резервировать");
    if (o.status === "reserved") actions += actionButton(o, "ship", "Отгрузить");
    if (o.status === "draft" || o.status === "reserved") actions += actionButton(o, "cancel", "Отменить");
    return '<tr><td><details><summary>№ ' + o.order_id + '</summary><ul class="order-items">'
      + items + '</ul></details></td><td>' + esc(o.customer)
      + '</td><td><span class="badge badge-' + esc(o.status) + '">' + esc(statuses[o.status])
      + '</span></td><td class="number">' + itemCount(o.quantity)
      + '</td><td class="number">' + o.discount + '%</td><td class="number available">' + money(o.total)
      + '</td><td><div class="cell-actions">' + actions + '</div></td></tr>';
  }).join("");
  return '<section class="panel">' + header + '<div class="table-wrap"><table class="orders-table" aria-label="Заказы">'
    + '<thead><tr><th>Заказ</th><th>Клиент</th><th>Статус</th><th class="number">Штук</th>'
    + '<th class="number">Скидка</th><th class="number">Итог</th><th>Действия</th></tr></thead><tbody>'
    + lines + '</tbody></table></div></section>';
}

function refreshStock(page) {
  const products = filteredProducts(page);
  $("#stock-body").innerHTML = productRows(products);
  const reportCount = $("#report-count");
  if (reportCount) reportCount.textContent = "Позиций в отчёте: " + itemCount(products.length);
}

function render() {
  if (!state) return;
  const page = activePage();
  const [label, title, description] = labels[page];
  $("#breadcrumb").textContent = label;
  $("#page-title").textContent = title;
  $("#page-description").textContent = description;
  $("#database-mode").textContent = state.demo ? "Временная учебная база" : "База склада";
  for (const link of document.querySelectorAll(".sidebar nav a")) {
    if (link.dataset.page === page) link.setAttribute("aria-current", "page");
    else link.removeAttribute("aria-current");
  }
  if (page === "overview") view.innerHTML = metrics() + '<div class="panels">' + productPanel(page) + movements() + '</div>';
  else if (page === "orders") view.innerHTML = ordersPanel();
  else view.innerHTML = productPanel(page);
  if (page === "report") refreshStock(page);
  $("#open-receipt").disabled = !state.products.length || !state.suppliers.length;
  $("#open-order").disabled = !state.products.length || !state.customers.length;
  view.setAttribute("aria-busy", "false");
}

function options(select, values, id) {
  select.replaceChildren(...values.map((entry) => new Option(entry.name, entry[id])));
}

function addLine() {
  const fragment = $("#line-template").content.cloneNode(true);
  options($("select", fragment), state.products, "product_id");
  icons(fragment);
  $("#order-lines").append(fragment);
  const removeButtons = document.querySelectorAll(".remove-line");
  for (const button of removeButtons) button.disabled = removeButtons.length === 1;
}

function openDialog(kind) {
  if (!state) return;
  const dialog = $("#" + kind + "-dialog");
  const form = $("form", dialog);
  form.reset();
  $(".form-error", form).hidden = true;
  if (kind === "receipt") {
    options(form.elements.product_id, state.products, "product_id");
    options(form.elements.supplier_id, state.suppliers, "supplier_id");
  } else {
    options(form.elements.customer_id, state.customers, "customer_id");
    $("#order-lines").replaceChildren();
    addLine();
  }
  dialog.showModal();
}

async function load() {
  state = await request("/api/state");
  render();
}

async function submitForm(event, kind) {
  event.preventDefault();
  const form = event.currentTarget;
  const error = $(".form-error", form);
  const submit = $('button[type="submit"]', form);
  const data = new FormData(form);
  error.hidden = true;
  submit.disabled = true;
  const payload = kind === "receipt"
    ? {product_id: Number(data.get("product_id")), quantity: Number(data.get("quantity")), supplier_id: Number(data.get("supplier_id"))}
    : {customer_id: Number(data.get("customer_id")), items: data.getAll("product_id").map(
      (id, index) => [Number(id), Number(data.getAll("quantity")[index])]
    )};
  try {
    let result;
    try {
      result = await request(kind === "receipt" ? "/api/receipts" : "/api/orders", payload);
    } catch (problem) {
      error.textContent = problem.message;
      error.hidden = false;
      return;
    }
    form.closest("dialog").close();
    if (kind === "order") {
      statusFilter = "";
      location.hash = "orders";
    }
    try {
      await load();
      notice(kind === "receipt" ? "Поступление зарегистрировано." : "Создан заказ № " + result.id + ".");
    } catch {
      notice("Операция выполнена. Обновите страницу для получения данных.", true);
    }
  } finally {
    submit.disabled = false;
  }
}

icons(document);
$("#open-receipt").addEventListener("click", () => openDialog("receipt"));
$("#open-order").addEventListener("click", () => openDialog("order"));
$("#add-line").addEventListener("click", addLine);
$("#order-lines").addEventListener("click", (event) => {
  const button = event.target.closest(".remove-line");
  if (!button) return;
  button.closest(".order-line").remove();
  const remaining = document.querySelectorAll(".remove-line");
  for (const item of remaining) item.disabled = remaining.length === 1;
});
for (const button of document.querySelectorAll(".close-dialog")) {
  button.addEventListener("click", () => button.closest("dialog").close());
}
$("#receipt-form").addEventListener("submit", (event) => submitForm(event, "receipt"));
$("#order-form").addEventListener("submit", (event) => submitForm(event, "order"));

view.addEventListener("input", (event) => {
  if (event.target.id === "stock-search") {
    query = event.target.value;
    refreshStock(activePage());
  } else if (event.target.id === "threshold" && event.target.validity.valid && event.target.value) {
    threshold = Number(event.target.value);
    refreshStock("report");
  }
});
view.addEventListener("change", (event) => {
  if (event.target.id === "order-status") {
    statusFilter = event.target.value;
    render();
  }
});
view.addEventListener("click", async (event) => {
  const button = event.target.closest("[data-order][data-action]");
  if (!button) return;
  const {order, action} = button.dataset;
  button.disabled = true;
  try {
    await request("/api/orders/" + order + "/" + action, {});
  } catch (error) {
    notice(error.message, true);
    button.disabled = false;
    return;
  }
  try {
    await load();
    const result = {reserve: "зарезервирован", ship: "отгружен", cancel: "отменён"};
    notice("Заказ № " + order + " " + result[action] + ".");
  } catch {
    notice("Операция выполнена. Обновите страницу для получения данных.", true);
    button.disabled = false;
  }
});
window.addEventListener("hashchange", render);
load().catch((error) => {
  view.innerHTML = '<div class="panel empty">' + esc(error.message) + '</div>';
  view.setAttribute("aria-busy", "false");
  notice("Не удалось загрузить данные склада.", true);
});
