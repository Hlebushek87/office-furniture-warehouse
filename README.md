# Оптовая торговля офисной мебелью со склада

Учебный проект по теме практики «Оптовая торговля офисной мебелью со склада».
Автоматизирует поступления, учёт остатков, оптовые заказы, резервирование,
отмену и полную отгрузку. Python демонстрирует процедурный подход,
Java — объектно-ориентированный. Данные хранятся в SQLite.

## Стек и требования

- Python 3.11+, встроенный sqlite3 с SQLite 3.37+; pytest для тестов.
- JDK 17, org.xerial:sqlite-jdbc:3.51.1.0.
- JUnit Jupiter 5.11.4, Maven 3.9+ для Java-тестов.
- sqlite3 CLI или DB Browser for SQLite — для отдельной работы с SQL.

## Структура

```text
sql/                    схема и демонстрационные данные
python/warehouse.py     процедурная реализация и меню
java/src/warehouse/     классы, JDBC-сервис и Main
java/test/warehouse/    JUnit-тесты
java/pom.xml            зависимости и конфигурация Maven
tests/python/           pytest-тесты
docs/                   бизнес-процесс, модель данных, тесты и сравнение
README.md               инструкции
```

Команды выполняются из корня проекта. Java-тесты расположены в java/test,
поскольку это явно заданный каталог; tests/ содержит Python-тесты.

## Создание SQLite вручную

Для Windows PowerShell и Linux/macOS:

```text
sqlite3 warehouse.db
```

Внутри консоли sqlite3, только для новой БД:

```sql
.read sql/schema.sql
.read sql/seed.sql
PRAGMA foreign_keys = ON;
SELECT * FROM stock_balances;
PRAGMA foreign_key_check;
PRAGMA integrity_check;
.quit
```

Команды с точкой принадлежат CLI, а не языку SQL. В DB Browser создайте новую
БД, выполните содержимое schema.sql, затем seed.sql во вкладке выполнения SQL.
Внешние ключи включайте на каждом соединении до транзакции. Повторно seed.sql
не загружается. Не выполняйте скрипты поверх рабочих данных.

## Python

Для Windows и Linux/macOS (вместо python при необходимости используйте python3):

```bash
python -X utf8 python/warehouse.py :memory: --demo
python -X utf8 python/warehouse.py warehouse.db
```

Меню само создаёт отсутствующую схему. Если данные ещё не загружены, введите
seed. При ручной предварительной загрузке SQL повторный seed не нужен.
Пример команд меню для новой БД:

```text
seed
receive 2 20 1
order 1 2:12
total 1
reserve 1
ship 1
stock 2
report 20
exit
```

## Java

Main создаёт собственную БД :memory: и демонстрационные объекты; seed.sql ему
не нужен. Все действия выполняются через одно соединение.

Для Windows PowerShell:

```powershell
mvn -f java/pom.xml compile dependency:copy-dependencies -DincludeScope=runtime
java -Dfile.encoding=UTF-8 -cp "java/target/classes;java/target/dependency/*" warehouse.Main sql/schema.sql
```

Для Linux/macOS:

```bash
mvn -f java/pom.xml compile dependency:copy-dependencies -DincludeScope=runtime
java -Dfile.encoding=UTF-8 -cp 'java/target/classes:java/target/dependency/*' warehouse.Main sql/schema.sql
```

Вариант javac: скачайте sqlite-jdbc-3.51.1.0.jar из Maven Central в java/lib.
В Windows PowerShell:

```powershell
New-Item -ItemType Directory -Path java/out -Force | Out-Null
javac -encoding UTF-8 -source 17 -target 17 -d java/out java/src/warehouse/*.java
java -Dfile.encoding=UTF-8 -cp "java/out;java/lib/*" warehouse.Main sql/schema.sql
```

В Linux/macOS:

```bash
mkdir -p java/out
javac -encoding UTF-8 -source 17 -target 17 -d java/out java/src/warehouse/*.java
java -Dfile.encoding=UTF-8 -cp 'java/out:java/lib/*' warehouse.Main sql/schema.sql
```

## Тесты

Одинаковые команды для Windows и Linux/macOS:

```bash
python -m pip install pytest==9.1.1
python -X utf8 -m pytest tests/python -q
mvn -f java/pom.xml test
```

При первом запуске нужны интернет и доступ к Maven Central/PyPI.
Каждый тест получает отдельную БД :memory:, создаёт схему и данные сам.
Python использует seed.sql, Java создаёт эквивалентные остатки через сервис.
Рабочие файлы БД не используются. Surefire сохраняет результаты в
java/target/surefire-reports. Путь к schema.sql для тестов задан в pom.xml.

Альтернатива Maven: загрузите junit-platform-console-standalone-1.11.4.jar
из Maven Central в java/lib. Он содержит JUnit Jupiter API и движок.
После компиляции основных классов команды Windows PowerShell:

```powershell
New-Item -ItemType Directory -Path java/test-out -Force | Out-Null
javac -encoding UTF-8 -cp "java/out;java/lib/junit-platform-console-standalone-1.11.4.jar" -d java/test-out java/test/warehouse/*.java
java -jar java/lib/junit-platform-console-standalone-1.11.4.jar execute --class-path "java/out;java/test-out;java/lib/sqlite-jdbc-3.51.1.0.jar" --select-class warehouse.WarehouseServiceTest
```

В Linux/macOS создайте каталог через mkdir -p java/test-out и замените
разделитель classpath с ; на :. Запускайте из корня: так находится sql/schema.sql.

## Бизнес-правила

Категории в БД: `table` (стол), `chair` (стул), `cabinet` (шкаф),
`pedestal` (тумба). Для схемы из предыдущей редакции с русскими кодами
создайте новый файл БД. Автоматической миграции старых данных нет.

- Товары учитываются в целых штуках, деньги — в целых копейках; НДС отдельно нет.
- Статусы: draft → reserved → shipped; отмена разрешена из draft/reserved.
- Создание заказа не резервирует товар. Резерв уменьшает доступный остаток;
  отгрузка уменьшает физический остаток и освобождает собственный резерв.
- Доступно = физический остаток − резерв. Отгрузка требует physical >= reserved_total.
- Отгрузка только целиком. Повторные операции и изменение не-draft запрещены.
- Дубликаты товаров запрещены. Создать пустой заказ нельзя; удалить последнюю
  позицию draft можно, но зарезервировать пустой заказ нельзя.
- Скидка от суммарного количества: до 10 — 0%, от 10 — 5%, от 50 — 10%,
  от 100 — 15%. Проценты не складываются. Итог округляется половиной вверх.
- Цена фиксируется в позиции; изменение количества не обновляет её из каталога.
- Проверки и записи объединены транзакцией IMMEDIATE; ошибка приводит к откату.

## Известные ограничения

- Дополнительные поля Table/Chair/Cabinet не сохраняются в БД.
- БД сама не контролирует переходы статусов и достаточность остатков — это
  ответственность приложения. Прямые изменения SQL могут нарушить инварианты.
- stock_balances отражает текущее состояние и не фильтрует движения по дате.
- Order — снимок состояния. Методы reserve/ship без сервиса меняют только объект;
  для сохранения используйте перегрузки с сервисом либо WarehouseService.
- Java использует int для количества и long для денег и отклоняет переполнения,
  включая промежуточные. Python вычисляет суммы целыми произвольной точности;
  входные значения полей ограничены диапазоном INTEGER SQLite.
- SqlFiles рассчитан на формат принятого schema.sql, а не произвольные SQL-скрипты.
- Частичных отгрузок, возвратов, нескольких складов и исторических отчётов нет.
