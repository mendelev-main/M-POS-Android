# A10.2 — временные индексы наличных и проекция номеров смен

15.11.2026. Продолжает [A10.1](A10-SCOPED-CASH-READS.md). Оптимизирует повторные чтения без изменения main schema9, существующих backup и финансовых записей.

## Контракт SC06–SC08

- SC06: номера вычисляются прежним ShiftDashboardRules.numbers из всех id/openedAt/sourceShiftId при холодном старте или изменении этих полей/состава смен. Последующие чтения выбирают только нужные номера по PK. Closing/counted/cash операции сами по себе не перестраивают последовательность. Номера в dashboard/ownerAnalytics/ownerPanorama берутся из одного reader.
- SC07: cash-entry маршрутизируется через индекс SQLite по shiftId, некорректные маршруты — через отдельный bad index, исходный payload — через PK main.workspace_documents. Hot path не сканирует JSON всего журнала и не выполняет глобальный COUNT cash-entry: число строк поддерживается транзакционно.
- SC08: rollback, INSERT OR REPLACE, DELETE, UPDATE/ID change, другой SQLite writer, закрытие/замена primary connection, clone/restore не оставляют устаревшую проекцию. Main rows/schema/identity/fingerprint не меняются от создания/read cache. Неизвестная/повреждённая финансовая информация не исправляется и не сбрасывается.

## Архитектура

ShiftReadIndex использует connection-local TEMP tables:

- mpos_a10_meta: версия производной структуры, main.data_version, готовность cash index, точный cashCount, numbersDirty;
- mpos_a10_cash: id PK, shiftId, bad; индексы shiftId и bad, без сумм/секретов/полного payload;
- mpos_a10_numbers: id PK и вычисленный номер.

Все вызовы — внутри Room.withTransaction на primary connection, что проверяется db.inTransaction. Нельзя вызывать этот helper из произвольной read connection. SQLite TEMP state привязан к connection; глобальных Kotlin maps/асинхронной invalidation между транзакциями нет.

Первое обращение к cash создаёт его таблицу из существующих cash-entry, вычисляет routing/bad в SQLite и count. Номера не требуют cash index: common metadata и последовательность инициализируются отдельно/лениво. Неизвестный JSON или отсутствие единственного текстового shiftId индексируются как bad, не игнорируются и не мешают сохранению диагностической fixture: последующий read отвергает повреждённую запись прежним decoder. UNION ALL выбранных shiftId и bad не дублирует строки: bad имеет NULL shiftId. Значения SQL связаны параметрами; chunk400 сохраняется.

TEMP triggers на main.workspace_documents обслуживают INSERT/DELETE/UPDATE cash-entry. INSERT OR REPLACE не увеличивает count повторно. Изменение ID и UPDATE OR REPLACE не зависят от recursive delete triggers. Основные данные и TEMP projection находятся в одной SQLite-транзакции: сбой/rollback возвращает обе части в прежнее состояние. Сбой записи cache не превращается в успешную финансовую операцию. Triggers на shifts помечают номера dirty только при INSERT/DELETE или реальном изменении id/openedAt/sourceShiftId; остальные поля не требуют полного чтения sequence.

## Внешние изменения и восстановление

TEMP triggers не видят другой connection. Перед использованием metadata сравнивается PRAGMA main.data_version того же primary connection с сохранённым значением. Commit другого writer вызывает полное пересоздание производного state при следующем чтении. Main snapshot зафиксирован Room transaction; другой writer не может изменить его между проверкой версии и чтением. Собственные записи primary обслуживаются синхронными TEMP triggers. Если connection потерян/закрыт, metadata отсутствует и cache строится заново. Смена dataset/clone использует другой connection и не наследует старый cache.

Это **не migration финансовых фактов**: нет нового номера в main.shifts, новых main tables/indexes/triggers, root versions, schema version или business revision. Холодное построение проекции — единственная подготовка. Старый APK/backup reader не видит TEMP state; старые native копии/legacy cash1 поддерживаются прежним reader. Legacy cash1 всё ещё требует full-read fallback до A01 promotion. Номера в текущей модели могут изменяться при добавлении источника/обратном времени согласно прежнему алгоритму; проекция пересчитывает их целиком, а не закрепляет потенциально неверный старый rank.

NativeSnapshotDatabase копирует только main.sqlite_master/tables. NativeRestoreValidator по-прежнему проверяет cash через all()/физический COUNT/contiguous ordinals, независимо от cache. Подготовленный frozen источник/его fingerprint не модифицируется. TEMP indexes не требуют schema10 или специального исключения из schema validator. После восстановления достаточно обычного первого чтения.

## Ограничения ресурсов

Холодное построение cash index линейно по накопленным cash-entry, номеров — по sequence; после relevant shift mutation полный алгоритм номеров выполняется один раз. Первое чтение после внешнего commit также может повторить построение. Поэтому не заявляется отсутствие cold-start зависимости от истории или O(1) для всех сценариев.

TEMP tables/indexes занимают дополнительную временную SQLite память/место под IDs/маршруты/номера до закрытия connection; управляются обычным SQLite TEMP storage, не включаются в backup и не хранят полные чеки/секреты. Лимит10смен не ограничивает количество движений внутри одной выбранной смены. Аналитика SalesReportRepository по-прежнему читает широкий набор фактов — A02 отдельно. Общие постоянные индексы других таблиц A08 не реализуются этим шагом. Нет обещания процента ускорения/многолетнего benchmark/меньшего main DB size.

## Проверки

ShiftReadIndexTest:

- QueryCallback считает реальные SELECT sequence: повторное чтение и изменение closing fields не перечитывают sequence; insertion/source change/rollback/cycle совпадают с исходным алгоритмом.
- EXPLAIN QUERY PLAN production query использует mpos_a10_cash_shift, mpos_a10_cash_bad и main workspace PK, без SCAN main payload table.
- INSERT OR REPLACE, DELETE/reinsert, смена ID, UPDATE OR REPLACE и rollback поддерживают точный count; malformed JSON не маскируется cache.
- Принудительный отказ TEMP index trigger откатывает финансовую команду, root/register/result и count; повтор после устранения причины проводится один раз.
- Холодная инициализация с rollback не меняет main schema/documents; новый вызов пересоздаёт правильные структуры.
- File-backed close/reopen, snapshot/validate/clone, одновременные независимые cache в двух DB и commit отдельного SQLite connection. Main schema/documents до/после cache одинаковы.

A10.1 cash/scoped/migration/paging tests сохраняются. Evidence команд и фактические counts — harness/build-log.md. UI не меняется; реальные Telegram/backend/печать не выполняются. Без push/release.

Локально15.11.2026:18адресных и356полных API36 data tests,548JVM tests, lint/debug/test APK/preflight/diff check — passed. Shared number source также подключён к Telegram opened в read transaction; реальная отправка не выполнялась. Полные команды/логи и ограничения — harness/build-log.md.
