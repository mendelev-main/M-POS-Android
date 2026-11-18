# A01.1 — история наличных отдельными записями

15.11.2026. Первый отдельный инкремент A01; приёмки и инвентаризации остаются следующими инкрементами. Суммы, правила кассы, revision смены, authors/time/commandId/result/audit не меняются.

## Решение и границы

Вместо новой SQLite-таблицы используется существующая workspace_documents с отдельными immutable записями cash-entry:<movementId>. Payload — прежний codec1 для одного движения плюс ordinal исходной последовательности. shift_cash становится небольшим marker2 {version,count}, revision корневого документа сохраняется при чистом переносе и увеличивается на новой операции. Это позволяет убрать перепись общего JSON без изменения Room9/identity/набора таблиц/native archive1/MPOSENC1. Полностью типизированная SQL-таблица/индексы — позже, после шлюза совместимости схемы из checklist.

При обычном запуске после NativeActivationStartup.open и применения настроек, до Telegram/runtime/FoundationScreen вызывается upgradeOnStartup. Для root1 выполняется одна transaction под InstallationGate: проверка → записи → marker. При любом обрыве Room откатывает всё. Root0/2 не берёт write gate, чтобы обычное пересоздание Activity не ломало незавершённую установку APK. Если cash repository используется без startup, первая новая операция умеет выполнить тот же перенос в своей финансовой transaction. Чтение/command replay не выполняет перенос.

Legacy root читается SQL JSON1 по одному items-элементу, без загрузки многомегабайтного payload в CursorWindow. Metadata читается отдельным scalar query. Сохраняется последовательность списка, даже при равных timestamps. Большие root требуют одноразовой обработки всей истории; перенос может увеличить время первого запуска. До записи проверяются уникальность ID/команд, ссылки на смены и правила cash movement. В формате2 дополнительно сверяются count, revision записей, ключ/ID, полный непрерывный набор ordinal. Смешанный root1+новые записи, потерянный marker/row и повреждение не принимаются и не «исправляются» сбросом.

Проверки restore разрешают новый prefix и продолжают сверять command fingerprints/results. В исходном файле и при readonly validation формат не изменяется: startup проверяет pending fingerprint до преобразования. Legacy native-копии поддерживаются новым reader; новый файл с marker2 не предназначен для восстановления старым APK. Downgrade не обещается.

Схема не меняется, однако это новый persisted document format. Декодер1 сохраняется. Existing backup/activation/fault tests должны пройти; копии оригиналов не удаляются ради оптимизации. Проверки экспорта/валидации очень больших legacy blob в остальных документах остаются отдельной задачей: этот инкремент не объявляет решёнными все CursorWindow/backup проблемы A01/A06.

## Критические секции

- Startup promotion только после проверки pending activation; нельзя переносить в MposApplication.onCreate или readonly validator.
- Promotion/новая строка/marker/register/result/audit атомарны, повтор старого commandId не переписывает документы и не меняет кассу.
- Старые строки после append не перезаписываются. Не мигрируются суммы или financial ledger, переносится только представление.
- Новые cash-entry не включаются в общий observeRevisions рабочего экрана; root shift_cash продолжает сигнализировать новые cash операции. Readers истории/отчётов сохраняются.
- Сохранение в individual JSON не отменяет чтение всей cash history в части текущих readers. Устранение глобальных чтений — A10; SQL-индексы и typed-table миграция — отдельный шаг. Ускорение не выражается в процентах без baseline. У отдельных SQLite-записей есть overhead ключей/страниц: уменьшение общего DB size не обещается. После удаления большого root SQLite может сохранить свободные страницы для повторного использования; принудительный VACUUM на старте не выполняется. При disk-full транзакция откатывается, startup останавливается с сохранёнными данными; нужна свободная память накопителя для завершения переноса.

## Проверки

ShiftCashRecordMigrationTest: legacy persisted fixture→закрыть/открыть Room→неизменный snapshot/replay→startup promotion→следующее движение; source result/fingerprint неизменны; повтор promotion no-op; startup без миграции при закрытом installer gate. Fault injection на каждой записи promotion и promotion+cash operation; lost reply; mixed/missing records отказ. Старый root больше2MiB читается и переносится по элементам. Проверка legacy snapshot и новый encrypted backup→validate→reopen→replay без новых записей.

Это fixture-проверка persisted старого формата, не заявление об установке старого production APK на физический планшет. Реальная пользовательская база отдельно не исследовалась. Полный data suite и результаты сборки — harness/build-log.md. UI тесты не добавляются. До результатов проверок инкремент не считать готовым.
