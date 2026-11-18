# Статус оптимизации M-POS

17.11.2026. Основание: [подробный чек-лист](OPTIMIZATION-IMPLEMENTATION-CHECKLIST.md) и [журнал фактических проверок](../harness/build-log.md). Все изменения пока локальны в main, без push/release. «Готово» — реализованный scope с локальными тестами, не полная физическая приёмка/универсальная гарантия производительности.

| Пункт | Статус | Сделано / что осталось |
|---|---|---|
| A01 | Частично | Cash/receiving/inventory histories разделены на записи с совместимым переносом. Полные typed headers/lines/counts, huge одиночные документы/старый huge-root copier ещё остаются. |
| A02 | Готово в текущем scope | SQL-отбор аналитики по периоду, originals возвратов, scoped shifts/invoices, exact streaming warehouse ledger и oracle equality. Ledger completeness и legacy fallback намеренно остаются линейными. |
| A03 | Готово в текущем scope | A03.1 baseline/A03.2 durable pins/A03.3 detached copy+validate и bounded workers;44Android/4process checks. SQL clone/final activation остаются под barrier. |
| A04 | Предстоит | Durable намерения сменных Telegram-отчётов: pending/sending/sent/retry/unknown, offline/restart/kill. |
| A05 | Предстоит | Disk lifetime/budget backup, уменьшение одновременных staging копий при сохранении AEAD/SAF read-back. |
| A06 | Предстоит | Проверки размеров до allocation и bounded/streaming runtime snapshots с legacy compatibility. |
| A07 | Готово в текущем scope | Workspace dependency matrix, точный bounded observer cache, свежие command snapshots. |
| A08 | Готово в текущем scope | Обоснованные SQL indexes, schema9→10/backup compatibility, EXPLAIN и synthetic read/write/DB/WAL measurements. |
| A09 | Готово в текущем scope | Keyset receipt paging, стабильный порядок и merged Web/native cursor без OFFSET. |
| A10 | Готово в текущем scope | Scoped cash/shift reads, TEMP count/number projection с прежней нумерацией; cold rebuild остаётся линейным. |
| A11 | Готово в текущем scope | Общие settings feed, indexed active/pending online projection, committed availability/debounce/retry/heartbeat. |
| A12 | Предстоит | Telegram pending lookup вместо обхода истории; после A04, без удаления старых journal evidence. |
| A13 | Предстоит | File-backed PDF upload и полосы ESC/POS, bounded render memory, byte/raster equality. |
| A14 | Предстоит, продуктовая развилка | Оптимизация длинного PDF без изменения состава. Пагинация — только после отдельного решения владельца. |
| A15 | Предстоит | Более мелкие stable-key lazy items, lookup maps; focus/scroll/autosave — ручная приёмка. |
| A16 | Частично: A16.1/2a | [Read-only managed storage inventory](A16-STORAGE-INVENTORY.md): размеры/recovery+pin owner graph/whole-stage leases; age-only cleanup отключён. Durable ownership proof/GC и crash checks предстоят. |
| A17 | Готово в текущем scope | Report compute вне admin lock/Room, suspend Telegram/SSE, cancellable HTTP/shared pool, remote authority cancellation. |
| A18 | Предстоит | Наблюдаемый APK cleanup и denied-delete/restart/cancel fault checks; существующий retry сохраняется. |
| A19 | Предстоит | Отделение codecs/legacy facade и уточнение архитектурных границ по затронутым use cases, без большого rewrite. |
| A20 | Частично | Есть индексы10k/100k и backup0/16/64photo baseline. Нет общего performance lane/heap/frame/p95 budgets на физическом планшете. |

После A16.2a:8пунктов с реализованным текущим scope (A02/A03/A07/A08/A09/A10/A11/A17),3частичных (A01/A16/A20),9предстоящих. Наличие кодеков/кеша/базовых retries до ревизии не выдаётся за закрытие соответствующего нового пункта.

Следующий пункт: **A16.2b — durable owner/reference proof и reconciliation**, затем отдельно безопасная очистка по M7. A16.1/2a read-only диагностика и процессные leases реализованы локально; разрешение на удаление не выдаются. A04/A12 и memory/disk/UI задачи остаются в общей очереди; порядок не означает автоматическое начало следующего этапа без задачи. Реальные backend/Telegram/печать и UI не проверяются автоматически вместо владельца. Финансовая история не очищается ради ускорения.
