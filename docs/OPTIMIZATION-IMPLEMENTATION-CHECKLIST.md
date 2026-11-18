# Перепроверка и чек-лист безопасной оптимизации

15.11.2026. Исходники fd9773a; основание — [первичная ревизия](OPTIMIZATION-AUDIT-2026-11-15.md), где приведены ссылки на код. Первичная ревизия runtime не меняла; последующая локальная реализация отмечена в соответствующих разделах и build-log.

Актуальная краткая сводка: [все20пунктов и остаток](OPTIMIZATION-STATUS.md). Ниже сохранены исходные выводы и отмеченные локальные итерации; выполненные измерения смотрите в соответствующих evidence/build-log.

## Результат повторной проверки

Проверены фактические вызовы, чтения/записи и существующие защиты критичных путей. Это статическая проверка реализуемости, а не выполненная оптимизация или гарантия отсутствия новых багов. На момент первичной перепроверки время, RAM, I/O и ускорение не измерялись; позднее добавлены локальные measurements A08/A03, без физического SLA. «Перепроверено» ниже не означает «исправлено».

Уточнения к первому отчёту:

- A18 понижен до P3: повтор очистки APK уже выполняется через restore().
- A14 — следствие согласованного формата одной PDF-страницы. Пагинация требует отдельного решения владельца.
- A06: chunking и лимиты уже есть; проблема в нескольких крупных представлениях данных в RAM и проверках после allocation.
- A07/A11/A12: часть invalidation уже исключена, revision caches и SSE cancellation/backoff уже работают.
- A17: runBlocking вызывается в worker/callback-путях; main-thread ANR этим не доказан. ReportViewModel уже использует Dispatchers.IO.

## Чек-лист по каждому пункту

Для всех пунктов: [x] повторно сопоставлено с кодом; [ ] реализация; [ ] адресные проверки; [ ] замеры до/после; [ ] приёмка. Актуальные implemented/evidence указаны отдельно для выполненных A01/A10/A08; остальные флажки описывают оставшиеся работы.

### A01 — большие JSON-истории

Прогресс A01.1: [история наличных отдельными записями](A01-CASH-RECORDS.md) реализована локально,548JVM/340API36 tests +lint прошли. Выбран совместимый промежуточный формат в существующей таблице, без Room schema bump. A01.2: [приёмки отдельными записями](A01-RECEIVING-RECORDS.md) реализованы локально; evidence в harness/build-log.md. A01.3: [история инвентаризаций](A01-INVENTORY-RECORDS.md) реализована локально, IR01–IR05; evidence в harness/build-log.md. Все три типа переведены на отдельные записи существующей таблицы. Полностью типизированные headers/lines/counts, большие одиночные документы и копировщик старых huge-root backup остаются отдельными задачами. A01 целиком не закрыт.

**Подтверждено. Риск внедрения высокий.** PostedReceivingCodec хранит весь список, InventoryCodec — историю вместе с черновиком, ShiftCashCodec — все движения наличных.

- [x] Переносить cash → receiving → inventory отдельными миграциями, а не одним rewrite (локальный row-format pilot, см. три контракта выше).
- [ ] Выделить headers/lines/counts и активные drafts, сохранить ID, revision, commandId/fingerprint, costPolicy и historical fields.
- [x] Чтение большой legacy истории live DB через SQL JSON1 по элементам проверено на API36 для cash/receiving/inventory >2MiB. Это не решает большой одиночный документ или общий копировщик старого backup; ограничения в контрактах.
- [ ] Сверить все записи, суммы, остатки и ссылки до переключения reader. Не запускать бизнес-команды повторно при переносе.
- [ ] Пройти шлюз совместимости backup ниже; проверить обрыв миграции и повтор запуска.

**Что может сломаться:** история, себестоимость, ссылки и идемпотентность. **Эффект:** локальная запись вместо переписывания всего архива, SQL-пагинация.

### A02 — аналитика читает всю историю

Локальная реализация AR01–AR05: [ограниченные выборки и потоковый склад](A02-REPORT-SCOPED-READS.md). Financial events/originals/scoped shift projections; modern invoice selection; exact streaming ledger без обрезания всей истории. Evidence в build-log. Legacy JSON/unit fallback и полный ledger scan остаются, физические бюджеты не измерены.

- [x] SQL-отбор событий по периоду/shift; отдельно получить исходные чеки для возвратов периода, даже если продажа была раньше.
- [x] Сохранить pure aggregation; сравнивать новый reader со старым как oracle на ограниченных synthetic fixtures.
- [x] Не обрезать весь stock ledger датой: исторический остаток требует соответствующих движений/проверенного checkpoint.
- [x] Проверить продажи вчера/возврат сегодня, delivery, исторические рецептуры, Web/native, midnight/timezone/DST и точное равенство всех итогов.

**Риск:** пропущенные возвраты и неверные остатки/прибыль. **Эффект:** короткий отчёт меньше зависит от срока работы базы. Materialized aggregates — после корректных выборок, не первым шагом.

### A03 — backup удерживает общий gate

**A03.1–A03.3 implemented locally, runtime scope проверен.** [Контракт BC01–BC12 и paired evidence](A03-BACKUP-CAPTURE.md). Ordinary export/protection держат barrier только на clone+fsync+pin; фото/validate после release. Final activation recheck намеренно остаётся атомарным.

- [x] Opt-in hold/wait/clone/photo/validate timings; baseline0/16/64JPEG×3 на API36: медианы held15/28/83мс, photo copy64≈66мс. Данные synthetic, physical p95 не измерен.
- [x] Спроектировать immutable DB snapshot и persisted photo pin set/lock order/bounds/fail-closed cleanup; BC04 — спецификация, не реализация.
- [x] A03.2/BC05–BC08: durable checksummed pins +all-instance cleanup под root JVM/OS lock, fail closed; прежний barrier сохранён. 25Android/9JVM checks и2реальных process interruption scenarios passed; команды/границы в build-log. Нет age-based unpin/reaper, A16 отдельно.
- [x] A03.3/BC09–BC12: detached copy/validate, guards/owned lease cleanup/semaphore2;9JVM/44Android и4process interruption verifiers passed. Парный same-run64photo gate86,778→18,029мс, без p95/physical/total-export обещаний. Пустой fresh media root исправлен без ослабления непустых pins.
- [x] A03.1:3JVM/15Android tests — исходная продажа/replay, photo edit+cleanup, cancel/failure и полный backup/protection roundtrip; без снятия блокировок. Настоящие kill/power-loss/physical acceptance следующих частей отдельно.

**Риск:** удаление фото между snapshot/copy, рассогласование с WAL. **Эффект:** меньше ожидания кассовых команд при photo copy/validate. У pinning остаются fail-closed orphan/limit rules; live .db без WAL не копировать. A16 GC не смешивать с этим этапом.

### A04 — сменные уведомления и durable intent

**Подтверждено для сменной отправки. Риск высокий.** shiftCommitted запускает coroutine; периодический replay покрывает ТТН/инвентаризации, не все сменные задания. Для месяцев/кварталов catch-up при следующей смене уже есть.

- [ ] В транзакции смены сохранять job: eventId/kind/dataset/period/cutoff/reportVersion и явно выбранную recipient policy.
- [ ] После commit worker обрабатывает pending; восстановление после запуска читает ту же очередь.
- [ ] Определить pending/sending/sent/retry/unknown и действия пользователя. Не повторять unknown автоматически.
- [ ] Проверить kill до/после commit, HTTP accepted→kill до ack, offline→restart, несколько закрытий в последний день, выходной в конце периода.

**Риск:** дубли, потеря отчёта или отправка другому владельцу после смены настроек. **Эффект:** намерение не теряется с процессом. Exactly-once Telegram гарантировать нельзя.

### A05 — пиковый диск backup

**Подтверждено; peak не измерен. Риск средний.** Snapshot, verification extraction, ZIP, encrypted file и контрольная расшифровка дают несколько временных копий.

- [ ] Составить карту lifetime файлов и предварительный budget места.
- [ ] Сначала освобождать уже ненужные промежуточные файлы; затем рассмотреть streaming decrypt/hash без контрольного полного ZIP.
- [ ] Сохранить AEAD authenticated EOF и чтение обратно из SAF, не заменять их flush.
- [ ] Проверить disk-full/provider failure/cancel на каждой стадии, unchanged live DB и peak staging на55MB fixture.

**Риск:** ложный успех и удаление нужного артефакта. **Эффект:** меньше диска/I/O; ранний понятный отказ. Свободное место облачного SAF provider может быть неизвестно.

### A06 — allocation до ограничения и runtime snapshot

**Подтверждено; OOM не воспроизведён.** Pre-read bounds — низкий риск, изменение snapshot-формата — высокий.

- [ ] Проверять ciphertext length до readBytes с учётом AEAD overhead; затем bounded reader.
- [ ] Для NativeRuntimeSnapshot убрать общую конкатенацию/base64 через versioned streaming/typed records, сохранив чтение прежнего формата.
- [ ] Проверить max+1, truncation/tag failure, invalid UTF-8/base64, large inbox и roundtrip legacy.

**Риск:** отказ допустимым старым файлам или несовместимый формат. **Эффект:** меньше пикового heap. Уже существующие48KiB chunks и64MiB limit не удалять без эквивалентных ограничений.

### A07 — workspace invalidation/cache

WC01–WC06 реализованы локально: [матрица зависимостей/observer cache](A07-WORKSPACE-OBSERVATION.md). Fresh command path сохранён; collector/dataset scope, exact inputs, cancellation retention и bounded raw-input fallback. Evidence — harness/build-log.md. Physical trace/ручная приёмка отдельно.

- [x] Составить dependency matrix: cart/catalog/recipe/balances/layout/parked/payment/metadata.
- [x] Сначала исключить доказанно чужие документы, затем Room table invalidations и cache по точным id/revision/payload +фиксированному Room/dataset instance (точнее одной revision).
- [x] Проверить stock change: реальные sale/refund/receiving/manual/inventory и состав/модификаторы; partial paid freeze, новый Room/dataset с теми же revisions и restart collector. Фактический encrypted restore/release APK upgrade отдельно не повторялся; ограничения в контракте A07.

**Риск:** устаревшая доступность и резервы. **Эффект:** меньше snapshot-пересборок. Backend/loyalty/Web receipts уже частично исключены из observeRevisions. Balance-only invalidation обязана сохраниться.

### A08 — индексы

16.11.2026 IX01–IX06 реализованы и проверены локально: [4индекса/schema9→10/backup gateway](A08-INDEX-MIGRATION.md). 361API36/549JVM+lint/build прошли; p95/DB/WAL и tradeoffs — в контракте/evidence. Production hardware/profile и публикация отдельно.

**Часть индексов отсутствует; эффект не измерен. Риск средний.**

- [x] EXPLAIN QUERY PLAN и latency на10k/100k для реальных WHERE/ORDER наAPI36; uniform и skewed synthetic workloads.
- [x] Выбраны4composite indexes; сравнение read/write p95/DB/WAL и одинаковых результатов выполнено. Цена записи/место выросли; без production SLA.
- [x] Шлюз index-only9→10: точные identities/структуры, архив1/MPOSENC1 прежние, исходник readonly, clone migration/canonical v1/pending recovery проверены.

**Риск:** замедление записи, лишний диск и несовместимость backup. **Эффект:** меньше scan/sort. Все предложенные индексы сразу не добавлять.

### A09 — OFFSET история чеков

Локальная реализация RP01–RP05: [контракт и проверки](A09-RECEIPT-KEYSET.md). Результаты запуска — harness/build-log.md. Схема10/backup и финансовые команды прежние; физическая приёмка отдельно.

- [x] Сохранить текущий порядок createdAt DESC,id ASC. Native keyset predicate: createdAt<t OR(createdAt=t AND id>lastId).
- [x] Web cursor строить по существующему encoded key; merge хранит отдельные курсоры по реально выданным строкам каждого источника.
- [x] Проверить ties, новые чеки между страницами, mixed Web/native; обход без пропусков/дублей.

**Риск:** потеря строк или смена порядка. **Эффект:** стабильнее поздние страницы. Не переносить id DESC из другого DAO. Поведение обновления открытого списка закрепить отдельно.

### A10 — дополнительные глобальные чтения смен

A10.1/SC01–SC05 и A10.2/SC06–SC08 реализованы и проверены локально: [выборки](A10-SCOPED-CASH-READS.md), [TEMP indexes и проекция](A10-SHIFT-READ-INDEX.md). Hot reads не загружают глобальные cash payloads/sequence и используют индексы/точный cached count. Source-chain алгоритм прежний, main schema/backup не меняются. Cold build/relevant sequence mutation остаются линейными; multi-year hardware benchmark и физическая приёмка отдельно не выполнены. Evidence — harness/build-log.md.

**Подтверждено. Риск средний.** История уже keyset по10; sequence и cash читаются шире.

- [x] После A01 выбирать cash по нужным shiftId (A10.1; legacy fallback сохраняет прежнюю полную проверку).
- [x] Сохранить ShiftDashboardRules/sourceShiftId: TEMP number projection по прежнему алгоритму, lifecycle/restore описаны в A10.2. Номера не записываются в main; business migration не требуется.
- [x] Локально сверить общий источник номеров dashboard/Telegram/owner, cash pending/imported baseline/page boundaries; форматирование печати прежнее. Scoped oracle/rollback/reopen/backup/foreign writer/index plan прошли. Реальная UI/печать/production data/performance приёмка владельцем этим не объявлена пройденной.

**Риск:** смена номеров и итогов. **Эффект:** страница10 смен меньше зависит от всей истории. Старые смены не удалять.

### A11 — backend polling

BN01–BN06 implemented locally: [StateFlow/TEMP pending и committed availability](A11-BACKEND-POLLING.md). Fresh guards/форматы/schema10 сохранены, детали проверки — build-log. Battery/физический Doze/production server не измерены.

- [x] Единый StateFlow настроек с initial disk read и invalidate после restore.
- [x] Затем indexed pending lookups и debounce availability по релевантным изменениям.
- [x] Проверить reconnect/sleeping/401/403/429/offline, cancellation/быстрый foreground/background и URL/ключ/dataset на fake transports/virtual clock +Room. Реальное устройство/сервер/Doze отдельно; на этапе A11 blocking JSON cancellation оставалась до A17.2; теперь её реализация описана в A17-CRITICAL-SECTIONS.md.

**Риск:** пропущенные события, stale availability и heartbeat. **Эффект:** меньше decrypt/DB/network операций. SSE уже отменяет call; интервалы heartbeat менять только по контракту backend.

### A12 — повторный обход Telegram-истории

**Подтверждено; revision cache уже существует. Риск средний/высокий.**

- [ ] После A04 добавить pending index для ТТН/инвентаризаций.
- [ ] Мигрировать journal evidence либо оставить совместимый reader; completed и retryAt отдельно.
- [ ] Проверить все состояния delivery, enable-since, restored dataset alias, первую новую ТТН после restore.

**Риск:** повтор старых отчётов и потеря unknown. **Эффект:** работа пропорциональна pending. Старые hashed markers не удалять вслепую; WorkManager не обещает точные30s.

### A13 — память PDF/печати

**Полные allocations подтверждены; peak не измерен. Риск средний.**

- [ ] PDF: file-backed multipart, файл жив до завершения request body, включая ошибки/отмену.
- [ ] ESC/POS: полосы в одном serial job на принтер с прежними init/cut/copies и общим бюджетом рендера.
- [ ] Fake HTTP/byte comparison, raster fixtures, большой чек/ТТН/несколько принтеров; реальное устройство принимает владелец.

**Риск:** преждевременное удаление PDF, повреждённый/повторный чек. **Эффект:** меньше peak heap. Отменённую отправку backup не возвращать. Около44MiB bitmap576×20000 — расчёт пикселей, не измеренный общий heap.

### A14 — длинный PDF

**Механизм подтверждён; согласованный UX. Продуктовый риск высокий.**

- [ ] Согласовать отказ от одной длинной страницы перед автопагинацией.
- [ ] До этого оптимизировать measure/draw, не менять состав/число страниц.
- [ ] Ручная приёмка50/500/5000 строк на телефоне, все итоги/позиции сохранены.

**Риск:** нарушение утверждённого формата. **Эффект возможной пагинации:** читаемость, но это отдельное решение, не автоматический bugfix.

### A15 — UI списки

**Подтверждено: lazy по категориям, внутри item — products.forEach. Риск средний.**

- [ ] Category header/product/footer сделать stable-key lazy items, сохранить визуальные контуры.
- [ ] Map countByProduct/liveById вместо repeated find каждой строки; затем таблицы аналитики.
- [ ] Проверить фокус/ввод/scroll/rotation и autosave; ручной UI и trace, без новых UI CI gates.

**Риск:** сброс ввода и перемешивание remember-state. **Эффект:** меньше композиции и поисков на большой категории. LazyColumn уже есть, речь о гранулярности items.

### A16 — retention/GC

**A16.1 + A16.2a реализованы локально; общей retention policy/GC пока нет. Риск удаления высокий.**

Контракт диагностики и следующие части: [A16-STORAGE-INVENTORY.md](A16-STORAGE-INVENTORY.md).

- [x] A16.1/SI01–SI04: opt-in read-only инвентаризация managed roots, размеры/references active/protections/prepared/generations/staging/journals, bounds/uncertainty без ремонта/удаления. Photo pins удерживают весь media scope; owner proof отдельно. Результаты адресных проверок — build-log.
- [x] A16.2a/SO01–SO03: whole-stage process leases, strict read-only pin owner graph, process-selected vs disk и before/after revision fence. TTL-only соседний staging cleanup удалён; отсутствие lease не доказывает освобождение. Проверки — build-log.
- [ ] A16.2b: durable ownership/reconciliation других/untracked staging, согласованный recheck и decision journal; затем GC только после доказательства недостижимости, с durable manifest и запретом при pending activation.
- [ ] Crash/restart на каждом шаге GC/rollback/restore; активное поколение никогда не удаляется.

**Риск:** потеря рабочей/защитной копии, повтор старого эффекта после удаления tombstone. **Эффект:** контролируемый диск. Первая итерация A16.1 — только диагностика. Staging cleanup — после отдельного owner/reference proof и crash checks; финансовую историю/result/audit не трогать.

### A17 — blocking bridges/auth lock

**A17.1/A17.2 implemented locally, runtime scope проверен.** [Контракт AB01–AB08](A17-CRITICAL-SECTIONS.md). Main-thread ANR не доказан, физические traces отдельно.

- [x] Для аналитики: короткое read admission → coherent snapshot → pure compute → generation/cancellation/recovery check; денежные записи сохраняют прежний adminTransaction.
- [x] Suspend callback для подготовки Telegram; ordered SSE channel buffer2 с backpressure и без runBlocking.
- [x] Logout/login/cancel, revoked dataset guard, порядок/медленный consumer и ожидание lock:569JVM+4финальных SSE tests,49адресных Android tests passed; команды/ограничения в build-log. Настоящий процесс restore/physical traces здесь не повторялись.
- [x] A17.2: отменяемый JSON HTTP/close response/shared default pool, remote lease с cancellation+очисткой CharArray при logout/login, propagation вместо ложного success;579JVM/46адресных Android tests passed. После shared pool прошли43адресных теста, после identity registry cleanup —19auth/HTTP tests; evidence в build-log. Долгий exact streaming warehouse snapshot и physical traces остаются отдельными ограничениями.

**Риск:** публикация отчёта после logout или потеря/перестановка событий. **Эффект:** меньше блокированных callback/worker threads и ожидания logout при чтении. Не вызывать adminTransaction внутри другой Room transaction.

### A18 — очистка APK

**Уточнено, P3. Риск низкий.** UpdateViewModel вызывает completedUpdate, затем restore; при неподходящем candidate restore повторяет clearDownloaded.

- [ ] Добавить наблюдаемый результат cleanup и fault test отказа удаления; durable cleanup-pending только при необходимости.
- [ ] Проверить denied delete/restart, cancelled installer и новую установленную версию.

**Риск:** удалить candidate, который ещё читает installer. **Эффект:** надёжнее диагностика места. Не утверждать, что retries отсутствуют или APK неизбежно накапливаются.

### A19 — архитектурные границы

**Подтверждён долг сопровождения, не bottleneck. P3.**

- [ ] Native settings codec отделять от legacy mapper за совместимым facade.
- [ ] Внедрять зависимости только в затронутых use cases; исправить расходящиеся ADR отдельно.
- [ ] Golden legacy fixtures, restore compatibility, lifecycle/dataset tests.

**Риск:** изменение persisted codecs и singleton lifetime. **Эффект:** проще сопровождение. Hilt/многомодульность сами по себе не являются оптимизацией; большой rewrite не нужен.

### A20 — baseline

**Performance lane не найден. Риск низкий для runtime, средний для CI.**

- [ ] Synthetic datasets: каталог1k/10k; чеки10k/100k/1M; складские документы1k/10k.
- [ ] Снять p50/p95, heap, DB/WAL/cache, SQL count, frame timing и gate wait на целевом планшете, cold/warm.
- [ ] Зафиксировать версии устройства/build/data; performance lane сначала не блокирует release до проверки воспроизводимости.

**Риск:** flaky CI и неверные выводы из debug/JIT. **Эффект:** выбор оптимизаций по измерениям. Проценты ускорения до baseline не обещать.

## Обязательный шлюз схемы и резервных копий

Выполнен локально для index-only9→10 в A08: NativeBackupArchive явно читает9/10; SHA оригинала и canonical v1 разделены; live upgrade/изолированный clone/pending journal/metadata types/фото/partial/replay прошли. Это не общий шлюз любых будущих изменений таблиц: пункты ниже при schema11+ требуют нового пересмотра.

Зависимость A01/A04/A08/A10/A12 и возможных materialized views. Новый индекс тоже меняет Room schema/identity.

- [ ] Разделить версии Room, ZIP-архива и MPOSENC1. Не менять шифрование ради SQL migration.
- [ ] NativeBackupArchive сейчас строго сравнивает schema. Добавить чтение только явно поддержанных старых схем.
- [ ] Старую копию мигрировать в изолированный candidate; live DB не использовать как staging.
- [ ] Согласованно обновить Room migrations/exported schemas, NativeSnapshotDatabase.tables/IDENTITY, NativeRestoreValidator/NativeSchema.
- [ ] Хранить отдельно checksum оригинального файла и fingerprint мигрированного candidate.
- [ ] Спроектировать app upgrade с pending activation journal и старым generation metadata: нельзя проверять старый fingerprint новой схемой вслепую.
- [ ] Проверить private protections/prepared и Web historical facts, активную смену, split payments, command replay, recipe snapshots.
- [ ] Legacy источник не удалять до успеха. После завершённой миграции не обещать downgrade старого APK на новую DB; восстановление — совместимой версией из защиты.

## Порядок внедрения

1. **M0:** baseline A20 и oracle сценариев, без изменения поведения.
2. **M1:** pre-read bounds A06, lifetime staging A05, lookup maps A15; отдельно file-backed PDF A13. A02 можно начать с SQL-отбора в существующей схеме и точной сверки результатов.
3. **M2:** полностью пройти шлюз схемы/backup/startup до первой миграции.
4. **M3:** durable shift outbox A04, затем A12. Не смешивать с переделкой всех документов.
5. **M4:** A01 по типам cash → receiving → inventory; затем A10. Отдельный проверяемый инкремент на каждый тип.
6. **M5:** обоснованные индексы A08, keyset A09 и дальнейшее A02.
7. **M6:** A07/A11/A17 после dependency matrix, cancellation и freshness tests.
8. **M7:** A03/A16 после pinning/reference protocol. Не менять оба одним большим commit.
9. **M8:** A14 только после продуктового решения; A18/A19 по наблюдаемой пользе.

## Критерии закрытия каждого инкремента

- [ ] Деньги/количества/исторические факты совпадают точно, rounding/costPolicy неизменны.
- [ ] Повтор commandId не создаёт второй эффект; исходные факты и result/audit сохраняются.
- [ ] Commit предшествует внешнему эффекту; ambiguous/unknown не повторяется автоматически.
- [ ] Проверены cancellation, отказ записи/потеря ответа, kill/restart и смена dataset/administration epoch.
- [ ] Новый cache ограничен и имеет полную invalidation; новые очереди имеют backpressure.
- [ ] Нет ухудшения по согласованным baseline-бюджетам.
- [ ] Backup/restore с нуля и upgrade с предыдущего выпуска совместимы.
- [ ] Для миграций/финансов/очередей — соответствующий полный data suite; для локального исправления — адресный набор и расширение при конкретном риске.
- [ ] Ручная приёмка затронутого интерфейса/оборудования, без добавления UI CI gates.
- [ ] Docs/parity/harness обновлены; нет секретов в логах; публикация — согласованным пакетом.

Без реализации и этих проверок нельзя подтвердить отсутствие новых багов. Сейчас выполнена перепроверка исходников и составлен план; profiling, новые миграции, fault-injection будущих реализаций и их приёмка ещё не выполнялись.
