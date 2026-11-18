# A07 — обновления и кеш рабочей зоны

Локальный этап16.11.2026, после A02. Не меняет правила Web/native, резервирование, финансовые команды или формат БД. Источник поведения — текущий WorkspaceSnapshot/CartEngine/WorkspaceAvailability и frozen Web1682c883; пользовательские уточнения по резервам/остаткам сохраняются. Схема10/backup1/MPOSENC1 прежние.

## Зависимости

| Источник | Что меняется в рабочей зоне | Как обновляется |
|---|---|---|
| products/categories | названия, цены, порядок, категории, единицы, tracking/negative flags, yield/себестоимость | Полное чтение каталога и graph |
| recipe_components | состав, расход, доступные порции | Полное чтение graph; уведомление не требует изменения revision родителя |
| modifier_groups/options | выбор/цены/состав модификаторов | Полное чтение каталога, включая прямое изменение таблиц |
| stock_balances | физический остаток, доступность с учётом cart/parked | Свежие balances, прежний неизменённый каталог |
| current | текущие позиции, клиент/скидки/доставка, владелец заказа | Свежие документы заказа, прежний каталог |
| parked:* +orders | резерв и принадлежность отложенных чеков | Свежие отложенные, проверка registry/уникальности владельцев |
| layout/home | проекция плиток/папок | Свежая проекция, availability может переиспользоваться существующим ViewModel |
| checkout +receipts | известный сохранённый результат продажи | Прежняя проверка unacknowledged receipt; receipt tick перепроверяет уже показанный completedReceiptId |
| catalog-product:*,web-product-metadata:*,web-catalog-basis | symbol/sellingBasis и импортированная metadata | Сравнение точных id/revision/payload, затем rebuild каталога |
| legacy web-original-source | fallback metadata для старых копий | При отсутствии sidecars консервативный rebuild на каждом workspace document tick; chunks не сохраняются в кеше |
| настройки/сотрудники/поставщики/приёмки/инвентаризация/наличные/backend/loyalty retry/Web receipts сами по себе | Snapshot напрямую их не читает | Только лёгкий отбор нужных workspace inputs; без повторного чтения/декодирования каталога. Если команда меняет stock/current/orders, соответствующая зависимость выше сохраняется |

SettingsRepository/AdminSession и другие наблюдатели интерфейса сохраняют собственные подписки. Исключение settings из WorkspaceSnapshot не выключает изменение темы, настроек, статуса администратора или уведомлений. Принятый online-заказ изменяет current/orders/parked и потому остаётся наблюдаемым.

## Контракт WC01–WC06

- **WC01:** WorkspaceRepository.observe использует Room invalidation для явно перечисленных таблиц, а не широкую выдачу products JOIN balances +всех document revisions. Recipe/modifier/balance-only изменения также включены. Нужные live documents/metadata выбираются по PK/диапазонам, без загрузки посторонних архивов.
- **WC02:** один WorkspaceObservationReader на подписку, один последний State. Каталог/рецепт переиспользуются для cart/layout/home/parked/balance-only событий. Exact input comparison включает payload, а не только revision: изменение metadata при том же revision не теряется. Событие без изменения результата не публикует повторный Snapshot. Дополнительно сохраняется прежний ViewModel cache availability.
- **WC03:** pending invalidations объединяются и очищаются только после успешного чтения. mapLatest cancellation/exception не публикуют недочитанный каталог и не теряют уже полученное изменение перед следующим balance/doc событием. Cache update — после завершённой Room transaction и ensureActive, под mutex. Незавершённая запись/rollback не становится источником кеша.
- **WC04:** новый reader работает только для наблюдения. Публичный snapshot() и все команды продолжают читать полный свежий каталог, документы и balances в transaction; в него кеш не передаётся. Продажа/возврат/приёмка/инвентаризация и split freeze остаются прежними бизнес-командами. `readCatalog/readSnapshot` — общий код сборки, не альтернативная финансовая модель.
- **WC05:** lifetime ограничен подпиской и конкретным Room instance. Между DB/dataset/generation/process никакого static/shared cache нет. Настоящее восстановление по-прежнему требует admission/restart; старый reader не переключается на новую базу. PRAGMA data_version внутри primary transaction дополнительно сбрасывает каталог после foreign connection commit при следующем чтении. Автоматическое пробуждение от стороннего SQLite connection без Room notification не добавлено; обычные writers приложения используют Room. Повторная подписка начинается с полного свежего снимка.
- **WC06:** дополнительно удерживаемые raw inputs metadata+live docs ограничены2Mi UTF-16 code units payload (консервативно до4MiB текста без overhead). При превышении кеш State не сохраняется; следующий tick читает свежие данные, output distinctUntilChanged подавляет одинаковые кадры. Это не лимит сохранённых заказов/товаров. Каталог/graph/последний Snapshot пропорциональны действующему набору данных; история ревизий в кеше не хранится. Кеш не сохраняется в backup.

## Проверки

Test-only LegacyWorkspaceOracle заморожен из исходного reader до A07. Сравнивается весь Snapshot, включая graph/balances/layout/home/current/parked/defaults/completed id.

WorkspaceObservationTest: cart не читает products повторно и сохраняет ссылки products/graph; посторонние документы по3MiB не читаются через CursorWindow и не пересобирают каталог; exact metadata payload при одинаковом revision; отменённый каталог→balance-only; rollback/fresh command read; реальный flow для recipe/modifiers без parent revision и balance-only; фактические sale/refund/manual/receiving/inventory изменения остатков; paid split freeze/final sale; foreign data_version; разные DB при одинаковых ревизиях и повторная подписка; fallback при нулевом тестовом бюджете кеша; реальный flow с30быстрыми транзакциями каталога/balances/cart и проверкой последнего согласованного снимка. Это тесты данных/корутин, без UI/Compose.

Команды и фактические результаты — harness/build-log.md. Визуальная приёмка и физический планшет отдельно. Проценты ускорения/frame timing/heap SLA без trace не заявлены.

## Ограничения и дальнейшие затраты

На каждом workspace_documents tick остаются чтение небольшой metadata/live выборки и сравнение значений. При relevant изменениях live documents заново декодируются; per-parked incremental decode не добавлен. Dirty каталог читается полностью; legacy fallback и превышенный raw-input budget могут требовать полного чтения на каждом tick. Карта зависимостей/SQL allowlist должны обновляться при добавлении новых источников Snapshot. Старый жизненный цикл ViewModel, очередь команд, публикация UI и её revision guards этим этапом не переписаны; A11/A17 отдельно. Наличие кеша не означает право принять оплату без транзакционной повторной проверки.
