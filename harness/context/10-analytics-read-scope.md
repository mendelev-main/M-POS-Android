# A02 — контекст безопасной оптимизации аналитики

16.11.2026. Задача владельца — следующий этап после A09, локально, без push. Использованы mpos-phase/mpos-domain; прочитаны инструкции, план M5, DATA/архитектура, native SalesReport/Warehouse/Owner readers и frozen Web1682c883 analyticsOrders/analyticsData. Новые продуктовые правила не вводятся. Календарь/точность/исторические рецептуры/стоимость/возврат в день выдачи остаются текущими native (явное решение владельца имеет приоритет над старым Web filter !returnedAt).

План выполненной реализации: AR01 SQL events+originals; AR02 полные пересекающиеся смены без полного JSON; AR03 linked/extra financial movements; AR04 range modern receiving и owner changed EXISTS; AR05 exact streaming full ledger. Подробный контракт/ограничения: ../../docs/A02-REPORT-SCOPED-READS.md. Reader работает в прежнем adminTransaction/owner transaction. Данные не мигрируются, финансовые записи не меняются. Все прошлые локальные A01/A10/A08/A09 правки сохранены.

Критичные решения:
- Исходные чеки возвратов дочитываются отдельно; selected saleIds передаются явно, чтобы original чужой смены не стал новой продажей отчёта.
- Для сверки смен нельзя ограничить её cash events календарём: выбирается полный денежный контекст пересекающейся смены. JSON нужен только событиям/оригиналам для детализации.
- Связанные складские движения ищутся также по documentId, не только по времени: испорченная дата не должна превратиться в ложное отсутствие проблемы.
- Для склада сохраняется exact completeness по всему ledger. Оптимизируются память/повторные обходы и SQL sort; checkpoint не выдумывается. Округления/REAL SUM не добавляются.
- Scoped reader не является глобальным валидатором всех чужих receipt payloads. Backup all-validation остаётся прежним. Marker/count проверяются; malformed receiving routing не пропускается молча.
- Legacy receiving root и unit resolution остаются безопасными fallback, не переписываются во время отчёта. Ограничения их стоимости документированы.

Test-only oracle заморожен до изменений, не используется приложением. Проверки результата и ограничения — ../build-log.md. Визуал/UI acceptance, физический performance SLA и remote pipeline не заявлять по этим data tests.

2026-11-16 A17.1: прежнее удержание adminTransaction на весь report reader заменено readAuthorized admission/final generation check, coherent captureSalesReport transaction и вычислением после её закрытия. Trusted ownerPanorama использует тот же capture. Потоковый складской accumulator остаётся внутри snapshot; finish вне него. Контракт/границы: ../../docs/A17-CRITICAL-SECTIONS.md. Финансовые команды/исторические правила/schema10 прежние; evidence build-log.
