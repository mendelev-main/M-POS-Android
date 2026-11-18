# Контекст 00 — 2026-10-23

Новый репозиторий был пуст (нет commits). Web срез `1682c88334e6fb13586ce4b530157c59ca062e43`. Web package уже `.web`, поэтому native берёт `com.mendelev.mpos`; новый ключ создаётся отдельно. На рабочем компьютере есть JDK 17, отсутствует стандартный Android SDK, gh не авторизован. GitHub connector доступен с admin/push; публикация может использовать Contents/Git API. Отсутствие local SDK не следует наследовать как вечное правило запрета тестов.

Пользователь просит инфраструктуру и документы до этапной реализации. В 00 входит только минимальный Compose экран для проверки APK; реальная каталогизация начинается в 01. Правила чужого репозитория не копируются. Статус проверки — исключительно build-log.

## Обновление 2026-10-24

Владелец авторизовал gh, четыре signing secrets установлены подготовленным скриптом. Полный run 40023385742 — success, подписанный APK 0.1.3.1/versionCode 1301 с закреплённым native certificate опубликован в Actions artifact. Блокер secrets снят; hardware acceptance остаётся pending. Исследование и реализация этапа 01 не начаты.

## Целевой стек, 2026-10-24

Создан `docs/STACK.md` (ADR-002) по запросу описать технологии для полного native parity. Это техническое решение, а не реализация 01. Отделены фактически установленные versions/dependencies от выбранных будущих компонентов. Все стадии сохраняют Kotlin domain, локальную Room transaction и независимую identity. Дополнительно определены Hilt/KSP, Coil, typed navigation/JSON, OkHttp/SSE, WorkManager, нативные PDF/XLSX/ESC-POS и Keystore. Версии будущих библиотек проверять при начале соответствующего этапа.

## 2026-10-27 — единая верхняя панель до следующих модулей

По запросу владельца переносим pinned renderTopbar, не начинаем склад04. NAV01–NAV03 в docs/TOP-NAVIGATION.md: M POS/Заказы/Приёмка/Чеки/Аналитика/Бронирования/События/смена/settings. Source Заказы=purchaseOrders (заказы поставщикам), не parked/web orders. Товары/debug доступны через настройки. Общая панель через navigation context с локальными command/editor locks; route saveable, смена из существующего ShiftViewModel/Room. Будущие разделы явно не реализованы, событий/инвентаризации без источника данных нет. Room8/снимки/финансовая логика/подпись/stable/main без изменений.

Локально API36 emulator-5554: TopNavigationUiTest и TopBarLayoutTest OK2; narrow520dp прокрутка/settings62dp, отключённые callbacks, все маршруты/recreation/editor lock. testDebugUnitTest/lintDebug/assembleDebug/assembleDebugAndroidTest passed. Сравнение исходного extracted Web header в Chrome1470px и native1600px/200dpi1280dp выполнено визуально с учётом density; это не автоматический pixel diff одинаковых viewport. Полная CI/regression/font-scale/dark/physical пока pending.

Final local NAV acceptance3tests passed35.252s: tablet68dp, narrow62dp, fontScale2 grows76dp and both ends remain reachable via scrolling.9Python/preflight/77unique JVM/lint/APK passed. Earlier80dp expectation corrected for Android nonlinear scaling; actual fontScale2 reachability now observed. Local generated build duplicates resolved outside Documents, docs/LOCAL-ANDROID.md; fullCI initial run cancelled before retry. No published release.

NAV CI628a4d1:89instrumentation passed; actual APK replacement preserved catalog/cart/parked/home, then updater driver stopped on obsolete «Смена» label. Header now exports stable topNav-* resource IDs; driver prefers IDs with legacy text fallback for pre-NAV stable APKs, and never bypasses a disabled modern control via body text.12Python tests pass; NAV integration verifies ID exposed through Android accessibility tree. Final UI/update CI required; local emulator disconnected after earlier3test pass, no user database reset performed. This is driver/accessibility metadata correction, not money/storage logic.

NAV01–NAV03 ci-verified: fullCI40417634988/2b05d53 SUCCESS,77JVM/12Python/lint/build,89instrumentation/API36 incl accessibility ID exposure,2scale/8UIseed/3financial fixtures and actualAPK1→2/data/replay checks passed. updated-workspace/shift screenshots reviewed; no header clipping/blocking overlays. Detailed source parity/geometry/connectivity/command guards in docs/TOP-NAVIGATION.md, evidence in build-log. All future modules still planned. Physical/dark/exact-paired-pixel acceptance pending; no main/release on this increment.

15.11.2026 NAV04: по явной команде внедрения выбран первый макет Отдельные капсулы. Общий MposTopBar, fixed chrome palette против feature-local theme drift, Manrope14/600 для всех labels,44dp/r16/21icons. Правые кнопки единым рядом gap8; счётчик после События. Права/финансы/маршруты прежние. TOP-NAVIGATION.md. Ручная приёмка pending, без push.

15.11.2026 NAV05: после принятия макета с outlines и icons применены48dp/r14/1dp border всем topbar controls, padding16/navgap8/min112-132-112; shared grid path добавлен, truck/receipt переиспользуют delivery/bill. Routes/access/finance untouched; visual acceptance pending.

15.11.2026 SET05: перенос settings-refined-columns в SettingsHome с реальными данными/существующими editor callbacks и gates. Header backup icon+admin+update+152wide theme, centered products62dp, equal independent columns and outlined modules/rows. AdminControl icon shell1dp/r14; authentication untouched. SETTINGS-VISUAL.md; compile/build-log evidence, no push.

15.11.2026 SET06/PURCHASE-LOAD: admin form icon removed, not the trigger. Purchases progress delayed600ms via cancellable LaunchedEffect(ui.pending), pending/locks/refresh preserved. BackupScreen layout compact, native export/inspection/preparation/Web/protection callbacks retained; duplicate technical text removed, historical-only Web claims removed, deferred counts factual, cash/active session confirmations intact. No repositories/auth/data changes.

2026-11-15: A01.1 начат как отдельный безопасный pilot cash-history. Решение: отдельные WorkspaceDocument вместо schema10 на этом шаге; существующая таблица/identity и защита backup сохраняются. NativeRestoreValidator разрешает и проверяет новые records, readonly проверка не мигрирует. Startup promotion строго после NativeActivationStartup, до Foundation/runtime; installer gate на root0/2 не берётся. Приёмки/инвентаризации отдельно. Контракт docs/A01-CASH-RECORDS.md, evidence build-log.

2026-11-15: A01.2 — отдельные receiving-entry записи в прежней Room9, marker receivings5. Старые1–4 читаются с исходной costPolicy; startup перенос после restore fingerprint, без перепроведения/изменения revision, склада или себестоимости. Append атомарен с проводкой; outcome требует сохранённый receipt/fingerprint. Backup validator принимает оба формата, не мигрирует candidate; root revision продолжает уведомлять Telegram. Контракт docs/A01-RECEIVING-RECORDS.md. Инвентаризация — следующий отдельный инкремент A01.3; без push. Проверки и ограничения — build-log.

2026-11-16 A08/IX01–IX06: schema10 — только4индекса receipts/refunds/stock_movements/shifts; поля/FK/financial facts прежние. Auto+explicit9→10, archive FORMAT1/MPOSENC1 отдельно, whitelist schema9/10+точные identities. Source9 readonly, migration только generation clone. Canonical v1 fingerprint сохраняет header9/known room_master id42 hash9 для index-only9/10, все остальные bytes/photos прежние; pending/protection/metadata fingerprints переживают upgrade. Не обобщать canonicalization на новую схему с изменением columns без отдельного шлюза. Контракт docs/A08-INDEX-MIGRATION.md; evidence build-log, без push.

18.11.2026 TA01–TA05: по решению владельца временный вход через Telegram владельца; код5минут/один вход, сессия30минут. Запрещены network/management/analytics/product manual stock+cost/backup export+restore. Полный пароль и процессная сессия сохраняются. Контракт: docs/TEMPORARY-ADMIN-ACCESS.md; backend не меняем, отправку проверяем fake transport.
