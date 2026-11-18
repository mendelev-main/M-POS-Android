# A10.1 — выборки наличных по нужным сменам

15.11.2026. Следующий инкремент M4 после [A01](A01-CASH-RECORDS.md). Использует отдельные cash-entry записи, не меняет их формат или данные. Первый инкремент A10; актуальное продолжение — [A10.2 TEMP indexes и номера](A10-SHIFT-READ-INDEX.md).

## Критерии

- SC01: текущая открытая касса читает только её cash payloads; при закрытой/отсутствующей смене сумма остаётся сохранённой expected/0, ручная история для этого не загружается.
- SC02: страница10 закрытых смен и активная смена выбирают только свои cash payloads. Итоги/порядок движений/курсоры/история без ограничения возраста прежние.
- SC03: legacy cash1 остаётся читаемым без миграции в read path; current cash2 использует SQL-фильтр по shiftId. Ничего не удаляется, schema9/identity/backup/archive/encryption прежние.
- SC04: replay читает immutable movement по resultId и проверяет равенство команды в одной транзакции с чтением result; пропавший/повреждённый result не выдаёт успех. Full validation для backup по-прежнему читает all и проверяет весь журнал.
- SC05: источник номеров — прежний ShiftDashboardRules.numbers + sourceShiftId. UI/печать/Telegram/owner reports сохраняют прежнюю нумерацию; cash pending, imported baseline, sales/refund/courier history сохраняют прежнюю арифметику.

## Изменения

Первый вариант A10.1 использовал SQL JSON1-фильтр items[0].shiftId. В A10.2 его заменяет ShiftReadIndex: TEMP routing indexes + main PK; cold build вычисляет routing из cash-entry в SQLite. В Kotlin попадают выбранные документы, не весь журнал. Inventory/receiving и бизнес-команды не меняются. Store.inShifts проверяет root/count, структуру выбранных records, ID/revision, ordinal в диапазоне и уникальность ordinal/command в выборке, существование связанных смен. Возвращает исходный ordinal order. История одной смены затем сортирует at DESC/id DESC, dashboard — как прежде at DESC/id ASC внутри movement rows. Повторы входных shiftId удаляются, параметры привязаны к SQL, большие внутренние списки делятся по400 для bind limit.

Непригодная для маршрутизации запись (не массив items, не ровно один item, shiftId не текст) включается в результат вне зависимости от выбранных IDs и приводит к отказу, а не тихому исключению из суммы. В A10.2 invalid JSON также попадает в bad index и отклоняется decoder. Это важно: простое IN по отсутствующему shiftId могло бы незаметно скрыть движение. Валидно маршрутизируемые чужие business payloads не декодируются в Kotlin. При выборе их смены они проверяются; общий backup validator по-прежнему отвергает повреждённые данные всего набора.

Store.movement делает PK lookup cash-entry:<resultId>, проверяет record и ссылку на смену; root/count проверяется перед lookup. Legacy fallback использует прежний полный validator, без записи. Финансовые commit/gate/CAS/result/audit/fingerprint и правила денег не изменены.

ShiftRepository.snapshot больше не читает весь cash journal; открытая смена получает inShifts(last.id), закрытая использует сохранённый expectedCash. ShiftCashRepository.history использует выборку одной смены, outcome — lookup результата; ShiftDashboardReader выбирает cash для не более11смен страницы+активной. Snapshot и dashboard остаются read transactions, атомарность прежних financial writers сохраняется.

## Нумерация и ограничения

A10.2 хранит производные номера только в TEMP SQLite table, вычисляя их прежним алгоритмом при cold read/изменении состава или порядка смен. Последующие чтения выбирают нужные ID по PK. Hot cash filter использует TEMP indexes и точный trigger-maintained count. Это не меняет main schema9/backup; данные пересоздаются автоматически после reopen/restore/external commit. Контракт lifecycle/совместимости/проверок — [A10.2](A10-SHIFT-READ-INDEX.md).

Первая инициализация и relevant sequence mutation всё ещё требуют линейной работы. SQL-индексы других разделов A08 и полная нормализация A01 — отдельны. Текущая смена пока выбирается отдельно в snapshot и в dashboard; обе выборки ограничены её данными.

Отчёт аналитики SalesReportRepository и общий NativeRestoreValidator намеренно сохраняют all; ограничения выборок аналитики — A02. Лимит10 касается количества смен, не количества операций внутри одной смены. Многолетний benchmark и физическая база владельца отдельно не проверялись.

## Проверки

ShiftCashScopedReadTest:

1.24закрытые+активная, обычная цепочка и imported source ordering, tied dates, imported cash baseline, counted difference, все страницы и номера против прежнего full-cash reader, modern/legacy и отсутствие writes.
2.Чужой маршрутизируемый повреждённый business payload не декодируется текущей кассой/страницей/replay; его выборка/full validation отклоняет. Unroutable record и missing/count mismatch не превращаются в нулевой расход.
3.450смен, empty/duplicate/много IDs, исходный порядок, PK replay/fingerprint conflict и invalid ordinal.
4.Реальная локальная продажа и возврат, затем частичная наличная оплата: результаты совпадают с full-cash reference, pendingCash не включается в currentCash.

Существующие cash/shift/payment/refund/backup tests сохраняются. Результаты — harness/build-log.md. UI не меняется, автоматические UI tests и реальные Telegram/backend/печать/оплаты не запускаются. Без push/release.

Локальные evidence15.11.2026:20адресных и352полных API36 data tests;548JVM tests, lint, debug/test APK, preflight/diff check — passed. Подробности команд/логов — harness/build-log.md. Device/remote CI verification владельцем этим не объявлены пройденными.
