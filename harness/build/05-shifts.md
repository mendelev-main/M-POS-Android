# Этап 05 — Смены и роли

13.11.2026: владелец выбрал новый макет «Касса», заменяющий описанную ниже раскладку от08.11. Cash слева, revenue/sales справа, операции/история ниже; контракт [SHIFT-CASH-LAYOUT](../../docs/SHIFT-CASH-LAYOUT.md), SHC01–SHC06. Paging/history/data правила прежние.

Уточнение2026-11-08: всю историю сохраняем и оставляем доступной, без годового удаления/скрытия. Экран читает по10 закрытых смен с кнопкой «Показать10 предыдущих» (keyset по closedAt/id), чеки/возвраты только выбранной страницы и текущей смены. Нумерация сохранена по прежним цепочкам. Сводка: «Итоги продаж» и «Выручка» в одной верхней строке, «Наличные в кассе» ниже на всю ширину. Контракт и ограничения хранения ручных движений — [SHIFT-HISTORY-PAGING](../../docs/SHIFT-HISTORY-PAGING.md).

Статус: in progress —05a cash CM01–CM05 и05b.1–05b.3 ci-verified/API36;05b.4 текущие H03/H04 ci-verified/API36/run41100246927; 05c.1 RPT01–RPT05 ci-verified/API36/run41184335908; UI05c.2 ci-verified/API36/run41186247439;05d.1 RG01–RG06 ci-verified/API36/run41188178378;05d.2 RS01–RS05 ci-verified/API36/run41293338713;05d.3 WH01–WH06 ci-verified/API36/run41305115280 attempt2/schema9; program checkpoint ready07a, device pending

## Объём

Открытие/закрытие смены, сотрудники/роли, отчёты и аналитика.

## Зависимости и источники

Порядок/зависимости: `PLANS.md`. Источник: `docs/SOURCE.md`, карта: `docs/PARITY.md`; архитектура/данные: `docs/ARCHITECTURE.md`, `docs/DATA.md`. Перед реализацией уточнить сценарии по pinned исходнику, добавить тестовые fixtures и acceptance details для этой итерации.

## Спецификация

[Сценарии, отказы и открытые контракты](../../docs/OPERATIONS-SPEC.md); [команды и регрессионные examples](../../docs/IMPLEMENTATION-CONTRACTS.md). Текущие проверенные scopes — PARITY.md; описание будущих отчётов не является evidence реализации.

## Системные контракты

[Доступ/аудит](../../docs/ACCESS-AND-AUDIT.md), runtime session и проверка capabilities в команде; [системные gates](../../docs/SYSTEM-ACCEPTANCE.md).

## Модульная детализация

[Контракты инкремента](../../docs/MANAGEMENT-REPORTS-SPEC.md); [карта модулей](../../docs/MODULES.md), [порядок/документационные gates](../../docs/DOCUMENTATION-PLAN.md).

## Приёмка

H01: повтор закрытия не дублирует; H02: деньги сверены; H03: use-case permissions; H04: admin session не переживает restart.

Для каждого критерия записать implemented / ci-verified / device-verified и evidence. Проверить happy path, отказ хранения, повтор действия и restart там, где есть сохранение. Детальные UI и integration сценарии уточняются при начале этапа.

## Вне этапа

Реальная рассылка отчётов.

## Контекст и результат

Значимые решения в `harness/context/05-shifts.md` при начале работ; наблюдаемые результаты в `harness/build-log.md`.

2026-10-29: 05a CM01–CM05 implemented, CI pending; manual cash deposit/withdrawal journal and exact reconciliation, same-command recovery. Контракт SHIFT-CASH-05A.md; single-owner только, roles/auth/analytics planned.

2026-10-29: 05a CM01–CM05 ci-verified/API36: [FullCI40853537689](https://github.com/mendelev-main/M-POS-Android/actions/runs/40853537689)/7293d9c SUCCESS; production runtime93c1f2c, screenshot helper7293d9c.136JVM/211instrumentation/0failures/0skipped,13Python/harness/lint/debugAPK/testAPK; actual debugAPK1→2 passed. Manual deposit/withdrawal, exact cash/close/count/carry, four-write rollback/SQL abort/lost reply/replay, owner/gate/CAS/concurrent withdrawal, unfinished split refusal, corrupt journal refusal, recreation/input retention and unknown-result locks passed. SHIFT CASH UPDATE PASSED: journal, closed summary, carry/current cash and original command replays preserved without duplication. Full-window modal/history screenshots inspected: readable, no overlap. Initial40852329275 failed only the modal screenshot helper (two Compose roots); helper corrected without weakening monetary assertions. Single-owner scope only; roles/auth/analytics and physical tablet/dark/150%/cold-process UI remain pending. Main/signing/SQLschema8 unchanged.

2026-10-29: начата подготовка05b; pinned employee/admin session source и текущие owner guards исследованы. Контракт docs/STAFF-ACCESS-05B.md, SA01–SA06 planned. Вопросы владельцу: группы прав, credential, runtime lifecycle. До ответов auth/runtime не менялись; H03/H04 остаются planned.

2026-10-29: решения05b приняты: employee/admin, общий заданный password только как salted slow verifier, отдельная runtime admin session; background сохраняет, logout/process death сбрасывают. 05b.1 A01–A04 implemented/CI pending; guards существующих admin commands, settings login/logout/indicator. Справочник/выбор кассира05b.2 и полный SA01–SA06 planned; STAFF-ACCESS-05B.md. Plaintext credential не записывается.

2026-10-29: 05b.1 A01–A04 ci-verified/API36: [FullCI40859068370](https://github.com/mendelev-main/M-POS-Android/actions/runs/40859068370)/645f179 SUCCESS;141JVM/215instrumentation/0failures/0skipped,14Python/preflight/lint/debugAPK/testAPK.2workspace-scale/18UIseed/15upgrade fixtures and actual debugAPK1→2 passed. ADMIN SESSION UPDATE PASSED: standalone new process starts without admin access; all prior catalog/workspace/shift/cash/financial/warehouse upgrade assertions retained. Slow exact verifier, wrong password/input clearing, monotonic limiter, serialized logout/commit, default locked new session, direct catalog/supplier/inventory/layout refusals without writes and cashier shift/deposit after logout passed. Login/logout/recreation preserved cashier/shift cash; unique administration navigation tag regression passed. Login/session screenshots inspected: shared controls, readable, no overlap. Plaintext supplied credential absent in main sources and local APK entries; privileged fixture credential absent in target APK. Initial40857960735/9bcf34b failed with duplicate topNav-settings (7 UI flows) and3 subsequent split-fixture workspace failures; distinct indicator tag fixed, no gates weakened. Read-only catalog row IDs allow updater same-row stock verification without granting edit access. Employee directory/selection, complete UI form revocation and full SA01–SA06 remain planned; no full05b/H03 completion claim. Background lifecycle is implemented by process memory; physical tablet/dark/150% remain pending. SQLschema8/main/signing unchanged.

2026-10-29: начат05b.2 по плану; EMPLOYEES-05B2.md. Независимые Employee/Command/Rules и strict payload1 codec EF01–EF05 implemented, локально146 JVM/0failures/0skipped,14Python,preflight/diff passed; debug build/lint passed. Вопросы владельцу о bootstrap «Локального владельца» и изменениях активного кассира отправлены; интеграция directory/shift actors ждёт ответов. Runtime/SQLschema8/исторические документы не изменены.

2026-10-29: решения владельца05b.2: перед новой сменой обязательно создать сотрудника; любые изменения кассира открытой смены запрещены до закрытия. ED01–ED06 implemented/CI pending: EmployeeRepository atomic CAS/results/audit/tombstones/admin+installation guards, shared staff UI и выбор кассира, active actor для open/close/cash/checkout/split/sale/refund, legacy смены/replay без переписывания. Контракт EMPLOYEES-05B2.md; SQLschema8 прежняя. Tests/actual upgrade выполняются; verified статуса пока нет. Test-only initializeCashierFixture явно создаёт кассира старых business fixtures до открытия; default APK не содержит bootstrap/bypass.

2026-10-29: 05b.2 EF01–EF05/ED01–ED06 ci-verified/API36: [FullCI40887920523](https://github.com/mendelev-main/M-POS-Android/actions/runs/40887920523)/e63b87c SUCCESS.148JVM/228instrumentation/0failures/0skipped;14Python/harness/lint/debugAPK/testAPK.2workspace-scale/20UIseed/16upgrade fixtures и actual debugAPK1→2 passed. Empty directory refuses new owner shift; active employee any edit refused; role/admin/deleted/CAS/race/direct authorization/installation/corrupt payload guards passed.3write-boundary rollback/SQL abort/lost response/reopen/replay/tombstone tests passed. Non-owner cashier split/sale/refund/cash/close after admin logout passed; wrong operational actor refused. Legacy owner active shift continues/closes, old v1 command replay unchanged, next owner open refuses. Employee UI optional phone/create/active lock/select/logout and unknown-result/known-reload-failure scenarios passed. EMPLOYEE UPDATE PASSED: roles/contact/revisions/tombstones, immutable old/current cashier name/ID/cash and original create/rename/open replays retained without writes. Existing data/update/signature checks retained. Light component screenshots card/list/selection inspected: readable/shared controls/no overlap; actual main navigation covered by existing suite. Target APK excludes fixture credential. SQLschema8/main/signing unchanged; physical tablet/dark/large text/new process form recovery remain pending. Full05b/H03/SA01–SA06 and analytics not declared complete.

2026-10-30: начат05b.3 по плану, ADMIN-FORMS-05B3.md AR01–AR05 implemented/validation pending. Runtime-only form epoch/command permit проверяется внутри adminTransaction; очередь не использует новый login для старого действия. Старые transient формы/preview/count и локальные confirmations/POS edit mode закрываются; durable drafts/history/outcomes остаются. Startup каталога читает draft в locked runtime без повторной записи, explicit resume после входа. SQLschema8/fingerprints/signing/main без изменений.


2026-10-30: 05b.3 AR01–AR05 ci-verified/API36: [FullCI41028916124](https://github.com/mendelev-main/M-POS-Android/actions/runs/41028916124)/ea7e656 SUCCESS.151JVM/235instrumentation/0failures/0skipped,16Python/preflight/lint/debugAPK/testAPK; actual debugAPK1→2 и все existing catalog/workspace/home/employee/shift/cash/financial/warehouse upgrade assertions passed. Native visible name+slot проверка и read-only HOME UPDATE PASSED без admin bypass. Runtime epoch, queued gate rejection, admitted transaction ordering, unknown-result recovery, locked legacy draft read/explicit resume и UI revocation прошли. Light component/admin-revoked и actual updated-home screenshots inspected: readable/shared components/no overlap. Первый screenshot использует component host, не главный navigation shell. Полный05b/H03/SA01–SA06 ещё не завершён; следующий05b.4 capability matrix review. Physical tablet/dark/large-font pending. SQLschema8/main/signing unchanged.


2026-10-30: 05b.4 текущие H03/H04 и SA01–SA06 в действующем owner-approved scope ci-verified/API36: [CI41100246927](https://github.com/mendelev-main/M-POS-Android/actions/runs/41100246927)/f668fef SUCCESS;151JVM/236instrumentation/0failures/0skipped,16Python/preflight/lint/debugAPK/testAPK и actual debugAPK1→2 passed. Downloaded JUnit/connected reports проверены: AdminCapabilityMatrixTest1/0fail/0skip,35 real repository calls с валидным ownerId получили access и не изменили ни одну persisted таблицу. Existing A/ED/AR и financial/warehouse/lifecycle/upgrade tests сохранены. Runtime без изменений; новые права/интеграции не добавлены, SQLschema8/main/signing прежние. Matrix и STAFF-ACCESS приведены к фактическим решениям; NEXT-IMPLEMENTATION-PLAN описывает05c/05d→06→07→08→09 и зависимости. Physical tablet/dark/large-font и полные backup/secret/integration ACC04/05/07 остаются pending. Отчёты05c кодом не начаты; решение владельца event-date sale/refund записано.


2026-10-31: владелец перенёс06/M16 и09/M20 в TODO без реализации; PRODUCT-TODO.md. Активная очередь05c/05d→07→08; backup07 охватывает реально реализованные модели01–05, не требует фиктивного06. Начат05c.1 RPT01–RPT05 implemented/validation pending, REPORTS-05C.md: pure exact BigInteger event-date report + authorized read-only Room snapshot. Подтверждены average только новых продаж и total включает delivery отдельно; cash drawer и report income различаются.8JVM/3instrumentation новых tests, UI05c.2 не начат; SQLschema8/signing/main прежние.


2026-10-31: 05c.1 RPT01–RPT05 ci-verified/API36: [FullCI41184335908](https://github.com/mendelev-main/M-POS-Android/actions/runs/41184335908)/2c0b08e SUCCESS; report runtime329417e, последующий код — только UI-seed batch budget.159JVM/239instrumentation/0failures/0errors/0skipped,16Python/preflight/lint/debugAPK/testAPK;3 SalesReportRepositoryTest passed. Downloaded JUnit/connected reports проверены. Actual debugAPK1→2 UPDATE E2E PASSED; ADMIN SESSION/EMPLOYEE/SHIFT CASH и прежние financial/warehouse assertions сохранены. UI seed22 прошёл с bounded360s общим лимитом, per-test/assertOK22 неизменны; scale budget180 прежний. Точные event-date sales/refunds, average new sales HALF_UP/empty0, delivery included/separate, exact BigInteger/negative net, DST/half-open dates, no-write authorized read/stale permit/reopen/corruption passed. SQLschema8/main/signing прежние; новый report UI/COGS/exports не заявлены.06/M16 и09/M20 в TODO по владельцу; активная очередь05c.2→05d→07→08. Physical tablet позже; новый APK для UI результата не выдаётся, экран аналитики ещё не подключён.


2026-10-31: начат05c.2 UI01–UI05 implemented/validation pending, ANALYTICS-UI-05C2.md. Main analytics route, saved dates/zone, request+epoch fences, shared Web-derived analytics cards, manual/preset/error/empty/locked states.3VM+2UI новых tests, TopNavigation real route/recreation обновлён; UI seed24, прежний общий360s/scale180/assertions сохранены.159JVM/local lint/debug/testAPK passed; новый финальный build/API36/upgrade pending.06/09 TODO; SQLschema8/signing/main прежние.


2026-10-31: 05c.2 UI01–UI05 ci-verified в logic/layout scope: [FullCI41186247439](https://github.com/mendelev-main/M-POS-Android/actions/runs/41186247439)/84ad98b SUCCESS first attempt.159JVM/244instrumentation/0failures/0errors/0skipped,16Python/preflight/lint/debugAPK/testAPK;2scale/24UIseed/16upgrade fixtures и actual debugAPK1→2 passed.3ReportViewModelTest/2ReportUiTest/root TopNavigation analytics+recreation passed. Manual/preset periods, negative/zero net, latest-request/error/retry, invalid dates preserve applied range, saved-date locked restart, logout/relogin stale-result rejection and dialog revocation verified. Wide/locked/narrow520dp/font150% component-host screenshots inspected: readable/shared styling/no overlap, main shell separately tested via TopNavigation. Palette-only follow-up c88ccb7 neutral track/no stop marker locally build/lint/159JVM verified; screenshots/CI are84ad98b, no separate post-palette instrument/device claim. Physical tablet/dark/exact Web pixel comparison pending. SQLschema8/main/signing unchanged;06/09 TODO. Next05d extended historical reports, не начат автоматически.


05d.1: [контракт RG01–RG06](../../docs/REPORT-GROUPS-05D.md), исторические сотрудники/категории/товары/количества/COGS/прибыль. JVM163/0fail/0skip, local lint/debug/testAPK и16Python/preflight passed; FullCI41188178378 выполняется.05d.2 shift/stock reconciliation planned.


2026-10-31: 05d.1 RG01–RG06 ci-verified/API36: [FullCI41188178378](https://github.com/mendelev-main/M-POS-Android/actions/runs/41188178378)/935d821 SUCCESS first attempt.163JVM/244instrumentation/0failures/0skipped,16Python/preflight/lint/debugAPK/testAPK; actual debugAPK1→2 UPDATE E2E PASSED с сохранностью данных и сбросом admin session. SalesReportRepositoryTest3 и ReportUiTest2 passed. Исторические имена/стоимость после live edit, no-write/reopen/corruption/epoch, original seller refund, separate units/IDs, exact rational line HALF_UP/discounted goods/net delivery profit подтверждены тестами. Light component-host analytics-groups/locked screenshots inspected: читаемо/общие компоненты/без наложений; это synthetic25BYN, main navigation отдельно покрыта существующим TopNavigation test. SQLschema8/main/signing прежние; physical tablet/dark/exact Web comparison pending. Следующий05d.2 — смены и сверка склада, затем07/08;06/09 TODO.


2026-11-01: [05d.2 RS01–RS05](../../docs/SHIFT-REPORTS-05D2.md) implemented/validation pending: whole-shift cash and sale/refund stock links, no writes; full inventory valuation/boundary balances outside this slice.


2026-11-01: 05d.2 RS01–RS05 ci-verified/API36: [FullCI41293338713](https://github.com/mendelev-main/M-POS-Android/actions/runs/41293338713)/9f1e08a SUCCESS first attempt.167JVM/245instrumentation/0failures/0skipped,16Python/preflight/lint/debugAPK/testAPK; actual debugAPK1→2 UPDATE E2E PASSED, admin new-process locked и прежние financial/warehouse data assertions сохранены. Downloaded reports: SalesReportRepositoryTest4/ReportUiTest2 passed. Cross-shift sale/refund/carry, whole overlapping shift, closed expected/count/difference mismatch, exact0.0004 ledger/missing/duplicate/orphan/date/command checks, no-write/reopen/authorization и UI logout passed. Light component-host analytics-shifts/locked screenshots inspected: readable/shared components/no overlap; нижний край карточки — позиция прокрутки. Main navigation отдельно в existing TopNavigation suite; физический планшет/dark/new shift rows150% и exact Web comparison pending. SQLschema8/main/signing прежние;06/09 TODO. Это сверка financial stock links, не полная оценка склада/исторические beginning-end balances. Остаток M15 требует следующего checkpoint до07a.


05d.3: [WH01–WH06](../../docs/WAREHOUSE-REPORTS-05D3.md), quantitative read model/unit schema9/legacy migration and UI implemented/validation pending (05d.3a); current-cost valuation approved, row rounding pending owner (05d.3b).07 not started.


2026-11-01: 05d.3 WH01–WH06 ci-verified/API36: [FullCI41305115280 attempt2](https://github.com/mendelev-main/M-POS-Android/actions/runs/41305115280/attempts/2)/883bbaf SUCCESS.173JVM/247instrumentation/0failures/0skipped,16Python/preflight/lint/debugAPK/testAPK. Downloaded HTML: WarehouseReportTest2/ReportUiTest2/RefundRepositoryTest8 passed; real8→9 preserves null legacy unit/old command replay/read-only reopen, SQL abort rolls back creation, all schema1..8→9 preserve stock/receipt. Exact0.0004/manual boundaries/unknown unit/incomplete ledger/noTracking, current-cost HALF_UP rows7.06, no partial money total and future-date rejection passed. Actual debugAPK1→2 UPDATE E2E PASSED with existing financial/warehouse fixtures and locked admin new process. Light component-host analytics-warehouse/locked screenshots inspected: readable/shared controls/no overlap, lower card edge is scroll position. Main navigation separately in existing suite; physical tablet/dark/new warehouse rows150%/large data/exact Web comparison pending. Schema9 only nullable movement.unit, JSON/fingerprints/main/signing unchanged. Attempt1 retained: Quickstep system ANR caused13 UI failures; unchanged emulator-only retry passed, no gates weakened. Earlier413039 failed old target8 assertion, corrected to9 and extended1..8;413037 intentionally cancelled after owner rounding reply. Programmatic checkpoint05 ready for07a,06/09 TODO, M17 excluded. Production package8→9 upgrade remains part of a future explicit release. Meaningful evidence/logs retained in harness.

2026-11-07: S01–S07 local implemented-partial — [SHIFT-WEB](../../docs/SHIFT-WEB.md). Добавлен read model сводки/последних20/отчёта, прежние финансовые write/role/partial-payment guards сохранены. Возвраты и доставка по утверждённым native-правилам; device/pixel pending.


2026-11-10: employee legacy role теперь metadata, отдельная AdminSession; operator dictionary permissions и формы — ../../docs/OPERATOR-DIRECTORIES-STAFF.md. Local implemented, runtime/device pending.

2026-11-15 A10.1 SC01–SC05 implemented locally: [выборки наличных по нужным сменам](../../docs/A10-SCOPED-CASH-READS.md). Snapshot/dashboard/history/replay без полного Kotlin cash journal в current row format; legacy/read-only и номера по source chains сохранены. Evidence — harness/build-log.md, schema9/formats прежние; A10.2 нумерационная проекция/индексация отдельно.

2026-11-15 A10.2 SC06–SC08 implemented locally: [TEMP indexes и numbering projection](../../docs/A10-SHIFT-READ-INDEX.md). Shared source для dashboard/owner/Telegram opened; hot path индексирован, cold/relevant mutation rebuild прежним алгоритмом. Main schema/backup unchanged. 18focused/356API36/548JVM+lint/build — passed; команды/ограничения в build-log, физическая/remote CI acceptance отдельно.

2026-11-16 A17.1/AB01–AB03 implemented locally: [read admission и coherent analytics capture](../../docs/A17-CRITICAL-SECTIONS.md), pure report compute после Room transaction, final generation guard, suspend preparation сменного/owner Telegram report. Мутации/денежная авторизация/исторические правила прежние. Evidence — build-log; A17.2 и physical traces не закрыты.

18.11.2026 RG07 implemented locally: [колонка себестоимости товаров](../../docs/REPORT-GROUPS-05D.md) в аналитике и общем PDF. Исторический расчёт/возвраты/переполнение покрыты JVM, PDF — data integration без Compose/UI тестов. Фактические результаты — build-log.

19.11.2026 RD01 implemented locally: [индикатор скидки истории чека](../../docs/RECEIPTS-VISUAL.md),23dp/% в строке соседних меток. Данные проверяются ReceiptPagingViewModelTest; UI manual, evidence build-log.
