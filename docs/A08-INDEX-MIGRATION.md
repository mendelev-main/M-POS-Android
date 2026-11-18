# A08 — четыре постоянных индекса и совместимость схем9/10

16.11.2026. Следующий M5 после A10. Меняет только индексы/служебный Room identity. Алгоритмы денег, количества, складских проводок, возвратов и нумерации не меняются. OFFSET/keyset A09 и выборки аналитики A02 — следующие отдельные инкременты.

## Приёмка IX01–IX06

- IX01: планы реальных SELECT подтверждают выбранные индексы, данные и ORDER BY до/после совпадают; замеры10k/100k, чтение/запись p95 и DB/WAL зафиксированы без нестабильного timing gate.
- IX02: обычная Room9→10 миграция и reopen сохраняют все бизнес-строки, активную смену, частичные оплаты, raw инвентаризации/рецепты/стоимость, результат команд/историю; отказ каждого DDL откатывает схему9, replay не создаёт второй эффект.
- IX03: архив версии1/MPOSENC1 не меняется, manifest schema9 и10 явно поддержаны. Manifest/SQLite version/Room identity должны совпасть; неизвестные схемы и неожиданные индексы не допускаются.
- IX04: схема9 мигрирует только в копии изолированного кандидата до его публикации. Source archive/checksum и рабочая БД не используются как staging. Отказ до journal не переключает набор/не меняет target.
- IX05: старый schema9 logical fingerprint v1 сохраняется после index-only upgrade. SHA256 исходного архива остаётся отдельным фактом; изменение бизнес-данных всё ещё меняет logical fingerprint.
- IX06: private protection/prepared, legacy generation metadata и pending activation journal до/после pointer остаются читаемыми; restart сначала проверяет frozen facts, а не переписывает их.

## Индексы

| Таблица/индекс | Колонки | Существующий запрос |
|---|---|---|
| receipts / index_receipts_createdAt_id | createdAt DESC, id ASC | история20чеков, включая текущий OFFSET; готовит A09 без изменения порядка |
| refunds / index_refunds_createdAt_id | createdAt ASC, id ASC | диапазон дат ORDER BY createdAt,id; reverse order для recent/history |
| stock_movements / index_stock_movements_productId_createdAt_id | productId ASC, createdAt DESC, id DESC | история движений одного товара без отдельной сортировки |
| shifts / index_shifts_closedAt_id | closedAt DESC, id DESC | закрытые смены/keyset по11строк |

Все прежние unique/FK индексы сохранены. Старый узкий stock productId index остаётся для count/FK; не удаляем его под видом оптимизации без отдельного измерения. Новые индексы не unique, не меняют допустимые значения или финансовые ограничения. Индекс receipts не устраняет стоимость самого OFFSET и не обещает отсутствие сортировок во всех других вариантах ORDER BY: A09/A02 отдельно.

CatalogDatabase.version10/exported10.json; явный MIGRATION_9_10 и AutoMigration9→10 для обычных builders/prepackaged/upgrade paths. SQL миграции — только4CREATE INDEX, служебный hash/version записывает Room. Экспортированные9/10 сравниваются: таблицы, поля и FK прежние. Новый identity4246aa71fa90a4d2aeef1414489abbbc, прежний9bb6667a9d85501c211c4629dbdaa2d2.

## Шлюз старых резервных копий

NativeBackupFiles содержит schemaVersion отдельно от FORMAT_VERSION1 и крипто MPOSENC1. Новый export содержит schema10; reader принимает строго9/10. NativeSnapshotDatabase сверяет реальную SQLite version с manifest и известным identity этой версии, затем прежние integrity/FK/фото/границы/runtime checks. NativeSchema.equal для9 сравнивает структуру с текущей10 без ровно четырёх новых индексов на expected side; остальные колонки/FK/index metadata проверяются точно. Это не разрешение произвольных extra/missing indexes в source9. Для10 сравнение полное.

NativeRestoreValidator создаёт отдельную current-schema БД для domain checks и копирует бизнес-таблицы. Room metadata тоже читается и проходит прежнюю проверку SQLite-типов, но не исполняет INSERT в scratch room_master_table: identity исходника проверен отдельно и не подменяет current authority. Source всё время readonly.

NativeActivation копирует проверенный source9 в новую generation; Room мигрирует этот clone9→10 до generationPrepared/journal. JournalMode.TRUNCATE, close/fsync/main directory sync завершают перенос. После миграции canonical logical fingerprint должен остаться равным source. Старый процесс не использует бизнес-repositories нового набора; открытие clone ограничено миграцией. User-confirmation, protection/stale target/partial provenance, seal/pointer/restart protocol сохранены. При ошибке до journal candidate удаляется, старый dataset остаётся активным. Оригинальный zip/encrypted file не мигрирует и не перезаписывается.

## Canonical fingerprint v1 для index-only9/10

Прежний fingerprint писал mpos-target-v1, schema9, все таблицы/колонки/SQLite-типы/сырые значения в определённом порядке и SHA фотографий; сами индексы в digest не входили. Единственная строковая разница от Room index migration — room_master_table.identity_hash id42.

Теперь для **явно поддержанных9/10** и корректного version-specific identity digest сохраняет header9 и канонизирует только id42.identity_hash к старому schema9 hash. Все остальные строки/типы/байты и фотографии хешируются прежним способом; другие room_master rows не игнорируются. Структурная проверка остаётся самостоятельной и строгой. Так прежний pending/source/target/protection fingerprint не становится ложным stale только из-за4индексов. Независимый тест старого алгоритма v1 сравнивается с новым до/после миграции.

Это правило только для index-only перехода с неизменными колонками. Будущую схему с другими таблицами/полями нельзя автоматически добавлять в whitelist без нового шлюза. Новая схема10/новые архивы10 не поддерживаются прежним APK9; downgrade не обещается. ApplicationId/сертификат/пароли/шифрование неизменны.

## Измерения

IndexQueryBenchmarkTest использует настоящий SQLite Android16/API36 и exported schema9,10k/100k строк **на каждую** из receipts/refunds/stock_movements/shifts. Это синтетический SQL workload, не реальные персональные данные и не end-to-end кассовая операция. Payload чеков/возвратов64байта; популярный товар получает25%складских движений, отдельный редкий товар — около1/1000. Есть tied timestamps. WAL/NORMAL,3warmups+15read samples,51write transactions до/после; p95 без требований к wall-clock speedup в CI.

Каждая write transaction вставляет по одной строке в4таблицы, не имитирует продажу с большим рецептом/печать/сеть. DB bytes измерены после checkpoint; WAL peak — наблюдаемый размер файла на границах write transactions, не непрерывный disk/RAM trace. После стадии after есть ещё51×4строки, так что разность DB size включает и небольшой прирост данных. Все SELECT возвращают те же строки и тот же порядок; EXPLAIN после индексов не содержит TEMP B-TREE для этих запросов.

Raw report и итоговая таблица добавляются по наблюдаемым результатам; команды и ограничения — harness/build-log.md. Отдельно первый uniform workload показал почти одинаковое время для товара с100движениями, поэтому добавлен hot-product случай для оценки больших историй, а не заявления об ускорении каждого запроса.

## Проверки и границы

IndexSchemaCompatibilityTest: реальный file-backed9→10, partial250/open cash1000/raw counts, продажи/возврат/фото и fingerprints; persistent fault каждого из4DDL (учтён повтор SQLiteOpenHelper); replay/reopen; encrypted9 prepare/activation, migration-checkpoint failure без target change; old pending/seal до/после pointer; неизвестный legacy index и manifest/SQLite mismatch отвергаются без source repair. Старые migration fixtures1–8 продолжают путь до10; обычные builders имеют AutoMigration9→10.

NativeBackupArchiveTest отдельно проверяет transport schema9 и отказschema11; полный data suite проверяет snapshot/activation/financial/warehouse сценарии. UI/реальные Telegram/backend/печать не запускаются. Физический production APK upgrade/реальная база владельца отдельно не проверялись. Миграции нужны время и свободное место под индексы/WAL; при отказе данные не сбрасываются. Ограничения одиночного huge JSON/CursorWindow/backup copier из A01 остаются; этот переход их не скрывает. Лимиты256MiB DB/512MiB total прежние. Без push/release.

## Наблюдаемые результаты API36

SQLite 3.44.3, emulator-5554. Финальный benchmarkVersion2 явно выполняет и читает результат WAL checkpoint; p95 в мс, один локальный прогон.

| Строк на таблицу | Запрос | До | После |
|---|---|---:|---:|
| 10000 | receiptPage | 5.830 | 0.085 |
| 10000 | refundRange | 5.760 | 2.955 |
| 10000 | productStockHot | 20.980 | 10.810 |
| 10000 | productStockSparse | 0.048 | 0.030 |
| 10000 | shiftPage | 2.500 | 0.522 |
| 100000 | receiptPage | 71.687 | 0.102 |
| 100000 | refundRange | 8.396 | 0.954 |
| 100000 | productStockHot | 97.977 | 83.234 |
| 100000 | productStockSparse | 1.165 | 0.504 |
| 100000 | shiftPage | 14.390 | 3.382 |

| Строк на таблицу | SQL write p95 до/после, мс | DB после checkpoint до/после, MiB | Построение4индексов, мс |
|---|---:|---:|---:|
| 10000 | 2.138 / 2.724 | 6.06 / 6.98 | 15.0 |
| 100000 | 1.617 / 2.183 | 59.30 / 67.88 | 111.6 |

[Финальный report с EXPLAIN/WAL](evidence/a08-hot-api36-2026-11-16.json). [Первый uniform report](evidence/a08-uniform-api36-2026-11-16.json) оставлен как история подбора; для storage/checkpoint используем только финальныйv2. Чтение страниц/периодов улучшилось ценой дополнительных индексов, места и write maintenance. Для редкого товара latency gain не гарантирован. SLA для production hardware/полного экрана не выводится из этих SQL-замеров.

Локально:549JVM +lint,361API36 data tests (включая финальныйbenchmarkv2) — passed. Подробности команд/прерванного transport run/повторного полного прогона — harness/build-log.md.
