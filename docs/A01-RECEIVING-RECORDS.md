# A01.2 — проведённые приёмки отдельными записями

15.11.2026. Следующий отдельный инкремент после [A01.1](A01-CASH-RECORDS.md). Инвентаризация и история заказов не меняются этим инкрементом.

## Формат и переход

Используется existing workspace_documents: receiving-entry:<receivingId>, immutable revision1, прежний record codec4 на одну приёмку плюс ordinal исходной позиции. Root receivings заменяется marker5 {version,count}. При чистом переносе root revision сохраняется; новая приёмка увеличивает её ровно на1, как прежде, поэтому Telegram revision cache остаётся корректным. Room9/schema/identity/table set/native archive1/MPOSENC1 прежние.

Legacy root1–4 читается SQL JSON1 по одному items-элементу с версией исходного envelope. Старый costPolicy1 без поля costPolicy восстанавливается прежним decoder как1; политика сохранённых приёмок не заменяется4. В новый single-record envelope записывается явная сохранённая политика. Старые накладные, строки, упаковки/единицы, суммы, даты, author/zone, стоимость и stock snapshots остаются теми же доменными фактами.

upgradeOnStartup вызывается после NativeActivationStartup и RestoredDeviceSettings, после cash promotion и до запуска Telegram/Foundation UI. Только legacy root требует write gate; root0/5 читает metadata без него, чтобы не ломать Activity recreation при installer gate. Promotion — одна Room transaction: проверить все записи/уникальность → insert rows → replace root. Перезапуск видит либо исходный root, либо целиком новый набор. Replay/read/backup validation сами не мигрируют. Если repository работает без startup, append умеет переносить старые записи в той же транзакции, что новая проводка.

Вся проводка по-прежнему атомарна: стоимость/остатки/ledger, новая запись/root, status заказа, draft, result/audit. Перенос не вызывает ReceivingPostingRepository.commit для старых приёмок и не создаёт новые финансовые/складские факты. Повтор команды сверяет сохранённую приёмку и fingerprint, не зачисляет повторно даже после закрытия смены.

## Целостность и интеграции

Сверяются count, непрерывный ordinal, namespace/id, immutable revision и глобальная уникальность receivingId/commandId/draftId/orderId. Unknown version, orphan rows, mixed legacy+new, missing rows, marker с items отклоняются без сброса. У cash marker2 также уточнён отказ при присутствии items: корректные создаваемые marker содержат только version/count.

PostedReceivingStore остаётся общим reader для поставок, приёмок, report/warehouse, StockDocumentReader, supplier/reference checks и Telegram ТТН. NativeRestoreValidator распознаёт новый namespace и проверяет Store, а не пытается трактовать marker5 как старый array codec. Новые row revisions исключены из общего workspace.observeRevisions; root продолжает сигнализировать изменения, а products/balances меняются как прежде. Receiving IDs/timestamps не меняются, поэтому ключи Telegram-дедупликации не создаются заново.

Обратная совместимость — чтение прежней базы/старых копий новым APK. Старый APK не умеет marker5/new namespace: downgrade на перенесённую базу не обещается. При повторном восстановлении startup сначала проверяет frozen fingerprint исходного формата, затем выполняет promotion. Источник резервной копии не изменяется.

## Ограничения

Это безопасный промежуточный row format существующей таблицы, не новая нормализованная SQL-схема headers/lines. Отдельная очень большая накладная всё ещё является одним payload; данный этап устраняет общий многомегабайтный JSON всей истории, не все возможные CursorWindow случаи. Глобальные readers/history checks ещё читают все документы; выборки периода/пагинация относятся к другим пунктам аудита.

Большой legacy root проверен для открытия рабочей базы и переноса через SQL JSON1. Это не доказательство восстановления произвольно большой старой копии: общий путь NativeRestoreValidator.validate ещё копирует исходные строки через CursorWindow. Старый архив с одной строкой сверх его лимита может быть отклонён до domain-reader; такое восстановление требует отдельной доработки копировщика. Новая копия после promotion не содержит общего root всей истории. Обход валидации или преобразование frozen candidate ради этого не добавлены.

У записей есть key/page overhead; уменьшение физического размера DB не обещается. Освободившиеся страницы после root остаются для повторного использования. Нужны временное место и время для первого переноса; disk-full/ошибка не сбрасывают данные, а блокируют startup до устранения причины. Принудительный VACUUM не добавляется.

## Проверки

PostedReceivingRecordMigrationTest: все4legacy версии; old fingerprint/policy1 сохраняются; fault на каждой startup записи, no-op/replay после продвижения и installer gate; disk-backed close/reopen; legacy validation; новый append не переписывает старую запись; encrypted backup→validate→reopen→replay; missing receiving не даёт ложный outcome; rollback всех9writes при legacy+standalone post; lost reply без повтора; история>2MiB из3000receivings и mixed/missing markers без потери строк. Большой набор синтетический и не изображает реально проведённые3000операций ledger.

Существующие fault-тесты расширены на дополнительную запись: posted order9writes, standalone8writes; assert root version в mixed-policy registry отражает marker5, сам record codec остаётся4. Первый запуск новых fixture-тестов показал неверную draft revision повторной standalone-приёмки и недостаточный размер тестовой истории; исправлены fixtures, бизнес-валидация не ослаблялась.

Локально:548JVM +lint и344API36 data tests прошли; адресный набор28tests прошёл. Команды/логи — harness/build-log.md. Это implemented с локальными evidence, не remote CI/device acceptance владельца. Физическая установка предыдущего production APK и реальная база владельца отдельно не тестировались; persisted legacy fixtures и data suite проверяются локально. Без автоматической публикации.
