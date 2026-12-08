# Данные и инварианты

15.11.2026 уточнение точности последнего прихода: актуальна policy4. Стоимость базовой единицы НЕ округлять до копеек:27BYN/кг при базеg сохраняется0.027BYN/г, а не0.03. Сохраняется точность склада до12дробных знаков HALF_EVEN для неконечного деления; конечные значения в этом диапазоне не теряют точность. Суммы строк накладной остаются monetary minor HALF_UP, но cost не является суммой платежа. Старые policy1/2/3 читаются и повторяются по своим правилам; новые posting/codec4. Ручная цена карточки уже конвертируется точно; последующая приёмка заменяет её последней ценой.

15.11.2026 — новое правило владельца для новых приёмок: себестоимость всего остатка заменяется ценой последнего прихода (policy3), без средневзвешивания. Сумма строки / фактически принятое количество в базовой единице,2знака HALF_UP. Пример:10кг по20 +10кг за270 → остаток20кг с текущей себестоимостью27BYN/кг. Нулевые строки не меняют стоимость; сумма накладной остаётся точной. Старые policy1/2 документы/команды, исторические себестоимости продаж/возвратов не пересчитываются. PostedReceivingCodec3 читает1/2/3.

12.11.2026 — новое правило владельца (заменяет прежнюю выдачу курьеру): доставка включена в итог чека, но новые оплаты не изымают наличные автоматически (deliveryCashOut=0). Товары20 + доставка5: наличные25 → касса+25; карта25 при пустой кассе разрешена, касса0; cash10/card15 → касса+10. Возврат новых чеков выдаёт исходную наличную часть без вымышленного возврата денег курьера. Старые чеки и Web-история сохраняют реально записанные deliveryCashOut/credit: при возврате отменяется только исторически выданный расход. Сумма доставки в отчётах отделена от фактического расхода курьеру; прибыль уменьшается только на фактический расход. Schema/package/signature не меняются.

Логические сущности/связи и раздельные версии: [DOMAIN-MODEL.md](DOMAIN-MODEL.md). Миграции/активация backup: [RESILIENCE.md](RESILIENCE.md).

## Будущая native модель

Идентификаторы — стабильные UUID/строки. Product: name/category/type (simple/composite), selling price/cost, stock base/display units, noStockTracking, allowNegativeStock, recipe yield/components, modifier groups/options, photo ID, POS layout, web flags. Флаги сайта храним при необходимости раньше 09, но не включаем сеть. Category, LayoutFolder/Tile, CartSession/Line, Receipt/LineSnapshot, StockMovement, Shift, Outbox вводятся по этапам, не целиком в bootstrap.

Деньги в расчётах — decimal (`BigDecimal`), итоговые суммы — minor units `Long`. BYN для первого каталога подтверждена пользователем2026-10-24; input/storage defaults01a в [FOUNDATION-CONTRACTS.md](FOUNDATION-CONTRACTS.md). Часть финансовой policy подтверждена25.10.2026: net line HALF_UP2/итог из округлённых строк, полный refund/cross-shift cash. [MONEY-03](MONEY-03.md) отделяет утверждённое от pending allocations; до закрытия применимых вопросов не выпускать финансовые операции. Валюта не определяется locale устройства; price input01a ограничен2 знаками, что не задаёт rounding политики будущей продажи. Проценты и дробные количества умножать decimal, округлять на определённых границах, не после каждого промежуточного действия. `Double` и UI-строка не являются источником сохранённой суммы.

Склад — decimal quantity с явной базовой единицей; отображаемую точность хранить отдельно. Запрещено округлять движения до 0.001. Масса кг↔г и объём л↔мл совместимы; масса↔объём и шт↔кг без отдельного контракта запрещены. Цена продажи не пересчитывается при смене display unit. Исторические движения не переписываются. Precision неконечного деления recipeYield (например,1/3) закреплена в [контракте01b](CATALOG-01B.md): точные промежуточные дроби, итоговый decimal scale12 HALF_EVEN.

Native решения для первоначального каталога и opening movement: [ADR-003](DECISIONS.md), [contracts](IMPLEMENTATION-CONTRACTS.md). Уточнение пользователя2026-10-24: остаток редактируется в карточке без обязательной причины. Внутри создаётся delta movement source=product_card и проверяется expectedStockRevision; прямое изменение UI не обходит ledger/transaction.

## Подтверждённые правила Web для переноса

- `noStockTracking` применяется к простому товару, исключая только его из ограничений/списания даже внутри вложенной рецептуры. Другие ингредиенты ограничивают доступность.
- `allowNegativeStock` по умолчанию false, разрешает дефицит только конкретного простого товара. Запас реально уходит в минус, не обнуляется; отключение флага минус не исправляет. Состав проверяет каждый ингредиент отдельно. Доступность сайта не превращается в бесконечность.
- Composite не получает собственный складской остаток; расход компонентов нормируется на recipeYield. Вложенность и модификаторы участвуют в расчёте, циклы запрещены.
- Возврат использует `stockConsumption` из продажи, включая прежние рецептуры и флаги, и защищён от повторения.
- Резервы текущей/отложенных корзин уменьшают видимую доступность, но не являются повторным фактическим списанием при оплате.
- Запись финансовой операции предшествует UI успеха/печати/сети. Ошибка записи — отказ; повтор должен быть идемпотентен.
- Инвентаризация сверяет version baseline; продажа+возврат с тем же числовым остатком всё равно инвалидирует baseline. Отмена черновика сохраняет уже сделанные корректировки и их историю.

## Перенос Web backup (этап 07)

Не читать sandbox соседнего package. Пользователь выбирает файл через Storage Access Framework. Сначала parse/validate/version/relations/units и preview, затем атомарный импорт в БД с staging для фото. Ошибка не оставляет наполовину импортированные продажи. Администраторская сессия не импортируется. Неизвестные поля/форматы — отчёт, а не молчаливое удаление. Проверить round-trip на синтетических fixtures v13; реальный backup в Git не хранить.


Уточнение01b: precision для recipeYield закреплена в [CATALOG-01B.md](CATALOG-01B.md): exact rational intermediates, aggregate per ingredient, final scale12 HALF_EVEN; underflow — явная ошибка. Ядро подключено к Room schema2/редактору; результат CI отражён в build-log.

03b.2b вводит Room7: receipts (unique command/session/shift+number) и historical receipt_products FK RESTRICT. Receipt payload1 хранит cart2/checkout1, округлённые суммы/платежи/сдачу/доставку, historical ingredient graph/flags/costs/category и exact consumption. Current/checkout очищаются только той же sale transaction, result/audit и stock ledger входят в commit. Доставка хранится в receipt.deliveryCashOut один раз; shift currentCash выводится из opening + receipt.cash − deliveryCashOut. Закрытие сохраняет expected/count/difference. UI оплаты/истории ещё отдельно; статус evidence в SALE-03B/build-log.

03b.3a добавляет split-progress workspace payload1 без Room migration: SavedCheckout +confirmed indices, монотоннаяrevision/tombstone, deterministic part operation keys иaudit. Receipt/stock/cash postings толькоfinal Sale, progress consumption атомаренсними. PendingCash=sum(amount) подтверждённыхcash частей (неgiven); currentCash считает завершённые продажи, closeShift приactiveprogress запрещён. Матрицаinitialparts послеfirstconfirm immutable доfuture unpaid-editor API; UI покане создаёт progress. Future warehouse/import writers должны использовать тежеguards/резервы, анеобходитьихчерезDAO.

03b.3b.2: split-progress2 хранит ordered partIds/nextPartId и confirmed indices в checkout snapshot. Переход1→2 только в транзакции новой команды; stable-ID aliases сохраняют прежние operation results. Ключ новой части =checkout commandId+part ID, fingerprint включает frozen context+target payment без mutable unpaid matrix/revision. Edit атомарно повышает checkout/progress revisions и пишет result/audit; null given допустим у unpaid, никогда у confirmed cash. Schema7/checkout1/receipt1 не меняются. Подробности и ограничения — SALE-03B.

03b.3c: CheckoutRepository.saveSplit сохраняет nullable given как unpaid input, без подстановки принятой наличности. Строгие normal save/final payments сохранены. До first confirm checkout-only строки имеют предварительные ID; после него IDs/nextId —durable progress2. SaleUi читает checkout/progress/work/shift/result одной транзакцией; несовпадение progress и checkout не превращается в новую оплату.


03c.2a Room8 adds immutable refunds, unique original receipt/command and foreign keys to receipt/refund shift. Refund snapshot1 retains original receipt, exact restored quantities/balance revisions and cash outcome. Active cash includes deliveryCashCredit−refund.cash in refund shift only; original sale postings remain. Full refund transaction advances register revision and each restored balance revision; no generic duplicate withdrawal. Evidence/scope: REFUND-03C/build-log.

04a.1: Supplier registry payload1 в Room workspace_documents namespace `suppliers`, SQLschema8 без изменений; supplier revisions/tombstones/simple refs + operation_result/audit в одной transaction. Формат и guard каталога — [SUPPLIERS-04A](SUPPLIERS-04A.md). Registry включать в будущий backup scope, не считать его временным workspace cache.

04a.2: persistent `purchase-draft` payload1 в workspace_documents/Room8: raw decimal fields + supplier/product snapshots + CAS document revision. Save/Clear+result+audit атомарны, stock/cost/defaults не меняются; [контракт](PURCHASE-DRAFT-04A.md). Включать в будущий backup scope; не cache.

04a.3: persistent `purchase-orders` payload1/Room8: immutable request snapshots, raw packaging +expected base/null, order/requestVersion1/pending; append+catalog purchase defaults revisions+draft clear+result/audit atomарны. Stock/cost не меняются. Historical product/supplier deletion guards и [контракт](PURCHASE-ORDERS-04A.md); включать в будущий backup.

04a.4: `purchase-orders` payload2 reads payload1/SQLschema8 unchanged. Separate order revision/requestVersion, previous request snapshots and cancelled actor/time; mutation+result+audit atomic, independent purchase-draft CAS untouched. Guards include historical removed lines. [Contract](PURCHASE-ORDER-CHANGES-04A.md).

04a.5: persistent `receiving-drafts` payload1/Room8: per-order draft revision/tombstone, order snapshot +raw invoice facts +product/stock/cost baseline. Registry/result/audit atomic; Save allows stale economic baseline, preview refuses it until explicit rebase. No stock/cost/order writes. [Contract](RECEIVING-DRAFT-04A.md); include in future backup.

04a.6: persistent `receivings` payload1/Room8 stores immutable invoice/order/economic baseline and posted changes/totalMinor/actor/time/command. Orders payload3 reads1/2, terminal received link/actor/time; receiving draft tombstone CAS advances atomically with product cost/revisions, tracked stock/ledger, result/audit. Policy-v1 final cost12 HALF_EVEN, positive economic underflow refused; line totals exact minor units. [Contract](RECEIVING-POST-04A.md). No cash movements.

Уточнение владельца2026-10-27: новая receiving cost policy2 —2fraction HALF_UP (3шт/10BYN→3.33; invoice total10.00 exact). Приходы payload2 reads1, per-record policy; прежние документы/result/replay/остатки неизменны. Quantity precision и другие операции не меняются. Подробности: RECEIVING-POST-04A.md, актуальная policy2 supersedes policy1 для новых приходов.

04a.7a: receiving-drafts payload2 reads1; ReceivingDraft.order nullable +optional ReceivingSupplier snapshot, reserved standalone slot `receiving:standalone`. Existing order fingerprints preserved; immutable history may contain many standalone receipts (unique invoice IDs), order uniqueness only for order refs. Existing receivings payload2 supports nullable order in nested invoice version2; no SQL migration. Reference guards cover standalone draft/history. See RECEIVING-STANDALONE-04A.md.

04a.7b: владелец подтвердил line quantity×unitPrice HALF_UP2, затем sum rounded lines (1.5×2.35→3.53; две строки7.06). Receiving draft payload3 reads1/2, priceMode+unitPrice raw; единственный источник суммы зависит от режима. Старые total fingerprints/replay неизменны, price fingerprint содержит режим/цену. Контракт RECEIVING-STANDALONE-04A.md.

04b.1: inventory payload1/SQLschema8, config+optional active draft scope/id/type/start timestamp/scheduled calendar date/product snapshots. CAS/result/audit atomic; old payload absence means disabled config. Snapshot on start informational, no physical count authority. Include durable document in future backup; no reset on corrupt/unknown version. Product references protected; stock/cost/cash unchanged. See INVENTORY-04B.md.

04b.2: inventory payload2 reads1, counts raw+stock baseline/process generation, immutable fixed product/actual/delta/actor/time/command/movement/stockRevisionAfter. Count3writes;Fix5writes, zero included, cost/cash unchanged. Tracking off/on now increases balance revision even when product-card stockEdited=false; no stock delta for tracking toggle. Legacy Configure/Start fingerprints retained. See INVENTORY-04B.md.

Inventory close04b.3: history payload3 reads1/2, loss policy1=negative delta × cost-at-Fix rounded HALF_UP2 per row then sum cents, surplus separate/unfixed excluded. Overflow=null/unavailable, never0. Close only persists history/marker/tombstone/result/audit, no stock/cost/cash writes. Scheduled marker actual local completion date; cancel/adhoc unchanged. See INVENTORY-04B.md.

04c.2: StockPeriod is transient UI state, inclusive local dates mapped to [start,next-day-start) using snapshot Clock.zone (DST safe); current balances unchanged by filtering. StockDocumentReader follows existing reason+source links to historical receipt/refund/receiving/inventory snapshots and verifies product/delta/command/time (inventory movementId too). Read-only, no new payload/schema. See STOCK-READ-04C.md, SD01–SD05.

05a: immutable manual cash journal `shift_cash` workspace payload1, SQLschema8 unchanged. Missing document means empty legacy journal; corrupt/unknown payload is refused without reset. Deposit/withdrawal stores exact positive minor units, optional normalized note, actor/shift/command/time and validated before/after. InstallationGate + Room commits journal/register revision/result/audit atomically. Current cash aggregates opening, finalized sales/refunds/delivery and manual movements exactly once; closed expected/count/difference remain stored, next opening carries counted cash without replaying the old journal. Original command replay returns its original movement even after closing/updating. Include this document in future backup. Contract: [SHIFT-CASH-05A](SHIFT-CASH-05A.md).

05b.1: admin session/attempt limiter process-memory only, not Room/workspace/preferences/SavedState/backup. Salted embedded PBKDF2 verifier is APK configuration chosen explicitly by owner, not plaintext/device credential. Admin authorization spans protected Room commit and serializes logout; operational shifts/receipts/cash actors remain unchanged until employee-directory block. SQLschema8 and durable payloads unchanged. See STAFF-ACCESS-05B.md.

05b.2: `employees` workspace payload1/SQLschema8, stable identity/revision/tombstone + operation_result/audit одной admin transaction. Отсутствие документа означает пустой справочник, legacy owner автоматически не создаётся. Новые смены требуют employee; исторические shifts.actorId/actorName неизменны. Все изменения кассира активной смены запрещены. [Контракт](EMPLOYEES-05B2.md). Registry входит в будущий backup scope, не временный cache.


## Историческая себестоимость отчёта05d.1

Контракт [REPORT-GROUPS-05D.md](REPORT-GROUPS-05D.md): сохранённые recipe graph и requests оплаченной строки → точная рациональная стоимость с модификаторами/noStockTracking → HALF_UP до копейки один раз на строку → сумма. Не использовать округлённый до12 знаков складской preview как промежуточное денежное значение. Две строки по0,005BYN дают0,02BYN. Текущие product cost/category/employee name не участвуют. Возврат полностью отменяет историческую стоимость и прибыль исходных строк в день возврата; группы сотрудников используют автора продажи. Это read-only проекция, не изменение стоимости товара/накладной/движений.


## Сводка смен и сверка ledger05d.2

[RS01–RS05](SHIFT-REPORTS-05D2.md): календарная сводка продаж и целая смена — разные разрезы. Смены выбираются по пересечению времени открытия/закрытия с диапазоном; суммы строки охватывают всю смену. Refund финансово относится к shiftId фактической выдачи; группировка продавцов05d.1 использует автора исходной продажи. Закрытый expected/count/difference остаётся сохранённым, дополнительно рассчитывается cash по всем финансовым событиям и ручному журналу; несоответствие показывается без записи. No partial-payment income до финализации.

Сверка sale/refund stock использует сохранённый consumption (и stock возврата), точный signed decimal delta, source/reason/hashed command/time. Правильная ссылка с неверным временем также проверяется; orphan финансовые движения периода видимы. Это не восстановление балансов из текущей рецептуры и не автоматическое исправление. Roomschema8 и payload formats не меняются; новые DAO запросы только читают существующие таблицы.


## Schema9: единица складского движения

05d.3a добавляет nullable `stock_movements.unit`. Запись через CatalogDao.movement сохраняет базовую unit simple-товара в той же транзакции, отвергая переданную несовместимую unit. Все production writers используют эту точку; количество/source/command/reason/replay неизменны. Migration8→9 только ALTER ADD COLUMN unit TEXT, без UPDATE/backfill. Старые null не означают piece. Legacy source документы могут дать unit в read projection после проверки связи, без записи в ledger. См. [WAREHOUSE-REPORTS-05D3](WAREHOUSE-REPORTS-05D3.md).


07.3b native restore: версии Room9 и native archive1 прежние. Локация working DB+photos выбирается immutable generation selector, legacy path поддержан без копирования при обычном APK update. Restore/pending/descriptor metadata вне business tables; archive/source financial payloads не пересчитываются. [Протокол и ограничения](NATIVE-ACTIVATION-07-3B.md). Приложение/сертификат/preferences/admin session не берутся из backup.

10.11.2026: purchase-draft codec2/working:true хранит raw рабочие поля для автоматического сохранения; codec1 сохраняет прежнюю strict validation. Это не финансовый документ: Place/Receiving используют прежние строгие денежные/количественные правила. Контракт: PURCHASE-AUTOSAVE.md.

2026-11-15 A01.1: [история наличных](A01-CASH-RECORDS.md) хранится по одному cash-entry в существующей workspace_documents, marker shift_cash version2/count. Legacy version1 читается; startup promotion после проверки restore выполняется атомарно, без изменения финансовых фактов/result/audit/register revision. Room9/identity/archive/encryption прежние. Downgrade старого APK на marker2 не поддерживается.

2026-11-15 A01.2: [проведённые приёмки](A01-RECEIVING-RECORDS.md) хранятся receiving-entry:<id>, record codec4+ordinal, root receivings marker5/count. Legacy1–4 читается и атомарно переносится после проверки restore; historical costPolicy, invoice/stock/cost snapshots, root revision и command/result остаются прежними. Новая приёмка дописывает одну запись и меняет marker в общей транзакции склада. Read-only validation не мигрирует. Room9/identity/archive/encryption не меняются; старый APK marker5 не читает.

2026-11-15 A01.3: [история инвентаризаций](A01-INVENTORY-RECORDS.md) отделена от config/draft: inventory root5/historyCount, immutable inventory-entry:<draftId> record codec4/ordinal. Legacy1–4 переносится после activation fingerprint, без перепроведения fixes/corrections, сохранённые stock/result/audit/root revision прежние. Count пишет только рабочий root; Finish добавляет одну историю атомарно со штатной командой. Room9/schema/identity/archive/encryption неизменны; downgrade старого APK на root5 не поддерживается.

2026-11-15 A10.2: [TEMP read indexes](A10-SHIFT-READ-INDEX.md) — производные route/count/number caches, только primary connection в Room transaction. Синхронные TEMP triggers+main.data_version, полное пересоздание после connection loss/restore. Не часть main schema9/backup/fingerprint и не финансовые факты; новые номера в shifts не записываются. Физический all-validator остаётся независимым от cache.

2026-11-16 schema10/A08: только4индекса, business columns/FK прежние. [Шлюз9/10](A08-INDEX-MIGRATION.md): Room10, ZIP FORMAT1, MPOSENC1 отдельно; старые9копии readonly, миграция clone до admission. Canonical mpos-target-v1 сохраняет header9/известный id42 identity9 для index-only9/10; остальные строки/фото хешируются точно. NativeSchema проверяет известные структуры/индексы/типы; неизвестные версии не допускаются. Frozen fingerprints/pending/protection совместимы; downgrade APK9 на DB10 не поддерживается.

18.11.2026 IV15–IV16: конфигурация инвентаризации поддерживает yearly (год с1января), monthly/quarterly и legacy weekly для совместимости. UI предлагает Месяц/Квартал/Год; выбор товаров/периода сохраняется admin Configure CAS-командами, пустой набор сохраняется как disabled. Нельзя подменять lastCompleted. Активный draft и история не переписываются; новые настройки применяются при следующем Start. Дата завершения scheduled закрывает её период, adhoc/cancel не закрывают; прежние правила сохранены. Архивный JSON/Room schema прежние, новые yearly значения читаются версией с поддержкой yearly.

18.11.2026 RYU01/02: смена единицы готового composite выхода g/kg→piece означает весь прежний выход=1шт. Ингредиенты/цена сохранены. В неоплаченных recipe-batch current/parked сохраняется число порций:2×300г →2шт., обновляются snapshot requests/refs/unit. Это не переоценка сырья/весовых stock-unit продаж; старые guards остальных переходов и частичных оплат сохраняются. Frozen paid receipts/refunds/stock ledger не переписываются. Контракт PRODUCT-STOCK-WEB.md.

04.12.2026. При проведении приёмки текущий неоплаченный заказ в той же транзакции получает новую себестоимость ингредиентов и их новые ревизии, если ссылки заказа совпадали с ревизиями непосредственно перед приходом. Цены продажи, состав, единицы, модификаторы, количество и скидки не меняются. Ранее устаревшие ссылки остаются видимыми для ручного пересчёта. Частично оплаченный чек защищён прежней блокировкой. Форматы склада, корзины и платёжных документов прежние.

04.12.2026. Формат закупки для следующего заказа хранится в существующих полях товара. Его обновляют сформированный заказ и проведённая приёмка с положительным фактическим количеством. Размер упаковки хранится в базовой складской единице. В формах закупки и приёмки старые коробки открываются как упаковки, бутылки пересчитываются в базовую единицу товара с сохранением известного количества. Архивные документы сохраняют исходные единицы.

04.12.2026. Смена размерности простого товара требует коэффициент «1 текущая единица = N новых». Остаток, минимальный остаток и содержимое упаковки умножаются на коэффициент, себестоимость за единицу делится на него. Цена продажи сохраняется. Транзакция закрывает прежний остаток отдельным движением в его исходной единице и открывает рассчитанный в новой. Сохранение требует актуальную ревизию остатка и полный доступ к складским значениям. Активные документы и связи, использующие прежние единицы, проверяются перед записью. До расчёта возвратов через межразмерностные преобразования смена единицы блокируется при наличии невозвращённого списания из оплаченного чека.

04.12.2026. Автоматический минимальный остаток для простого товара рассчитывается в базовой складской единице по последним трём положительным остаткам в момент формирования заказа. Первое наблюдение заполняет пустой минимум, два значения усредняются, три дают медиану. Черновики, заказы с уже ожидаемой поставкой этого товара и товары без учёта остатков не добавляют наблюдений. Ручная смена минимума либо складской единицы очищает накопленные наблюдения. При сохранении заказа минимум и наблюдение записываются атомарно вместе с заказом.

07.12.2026. Сканирование в «Поставках» открывает выбор по текущему списку ожидающих заказов и черновиков. У каждой новой приёмки без заказа свой идентификатор. Формат черновиков v6 также сохраняет признак непроверенной суммы после скана. Чтение версий 1–5, единицы товара, расчёт стоимости и транзакция проведения сохраняются.

07.12.2026. Динамическая цена для простых не весовых товаров поддерживает перепродажу белорусских товаров ИП без начисления НДС при продаже. Карточка хранит общий предел и целевую надбавку. Приёмка хранит сумму НДС по строке, оптовую надбавку и отпускную цену производителя, когда она нужна. Цена рассчитывается за складскую единицу с округлением вниз до копейки. Цена, валовая закупочная себестоимость и остаток записываются при проведении общей транзакцией. Черновики и проведённые накладные сохраняют параметры расчёта. Импорт и отдельные скидки, доставка и фасовка требуют другого правила.
