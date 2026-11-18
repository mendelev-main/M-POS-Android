# A01.3 — история инвентаризаций отдельно от рабочего пересчёта

15.11.2026. Продолжение [A01.1](A01-CASH-RECORDS.md) и [A01.2](A01-RECEIVING-RECORDS.md). Оптимизация хранения, без изменения правил пересчёта, ролей, UI или складской арифметики.

## Контракт и приёмка

- IR01: legacy inventory1–4 читается с прежними defaults/правилами; история, отмены, config/lastCompleted, активный draft/raw/generation, fixes/corrections и все идентификаторы сохраняются.
- IR02: startup перенос атомарен, после NativeActivationStartup fingerprint/settings, до Telegram/UI. Не вызывает бизнес-команды, не создаёт движений, не меняет себестоимость/остатки/result/audit/root revision. Сбой каждой записи откатывает перенос. Root0/5 не захватывает закрытый installer gate.
- IR03: Configure/Start/Count/Fix/Correct сохраняют только рабочий root; Finish добавляет одну immutable историю и обновляет root. Stock/result/audit/history/root коммитятся вместе. Replay и stale-generation guards прежние.
- IR04: все production readers, Telegram и backup validator читают оба формата; readonly проверка не мигрирует frozen candidate. Snapshot/restore нового формата сохраняет активную и закрытую части.
- IR05: multi-megabyte legacy history читается SQL JSON1 по элементам, без всей истории в одной строке CursorWindow; count/ordinals/IDs/revision/duplicate/draft-history collisions проверяются без сброса.

## Формат

Таблица workspace_documents и Room9/identity прежние. Root inventory version5 содержит config, draft и historyCount, без history. Revision root — прежняя бизнес-ревизия; pure promotion сохраняет её, обычная команда увеличивает на1. Immutable inventory-entry:<draftId>, revision1, содержимое InventoryCodec4 с одной историей и ordinal исходного порядка. Config/draft внутри envelope индивидуальной записи — пустые defaults; рабочее состояние живёт в root.

InventoryCodec остаётся переносимым array codec1–4 и используется для старых fixtures/снимков доменной модели. InventoryRecordStore — единая точка чтения persistence: scalar header/json_remove(history) и json_each для старого root, отдельные rows для нового. Старые1/2, как прежний decoder, не содержат истории;3 допускает прежний формат counts,4 сохраняет corrections. Политика оценки недостачи1 и исторические snapshots не пересчитываются.

После переноса ввод raw количества не сериализует и не записывает все прошлые пересчёты. Порядок истории, config/lastCompleted и даты завершения прежние. Все readers ещё получают полный InventoryDocument и выполняют полную валидацию: уменьшение записи уже реализовано, периодные SQL-выборки/отказ от полного чтения — отдельные пункты A02/A10.

## Безопасность перехода

Promotion выполняется в одной transaction под InstallationGate только для root1–4. Если startup не был вызван, первая новая команда переносит старые records внутри своей же транзакции. Не перепроводит Fix/Correct/Finish прошлого. Первый перенос может требовать дополнительного времени/места; при ошибке startup блокируется, база не сбрасывается. Часть A01 cash/receiving может уже быть перенесена — это допустимо, каждый перенос независимо атомарен и повторяем.

Snapshot repository, запрет удаления использованного товара, StockDocumentReader, TelegramRuntime и NativeRestoreValidator используют Store. Root остаётся в observeRevisions, individual rows исключены; существующие cache/dedup ключи Telegram сохранены. Проверка копии только читает, не меняет frozen fingerprint. Native archive1/MPOSENC1 и состав schema прежние. Новый APK читает старую базу и копии; downgrade старого APK на marker5 не поддерживается.

## Ограничения

Активный пересчёт и одна завершённая инвентаризация всё ещё являются отдельными JSON payload. Если один документ сам по себе превысит CursorWindow, дальнейшее разбиение counts/lines потребует отдельного этапа. Общий копировщик старой резервной копии ещё читает исходные строки целиком: архив с одним огромным legacy root может быть отклонён до domain-reader. Тест большой live DB не считается доказательством восстановления такого архива. Текущие snapshots после promotion не имеют общего history root.

Не обещается меньший физический размер базы: есть overhead отдельных ключей и free pages. VACUUM/удаление истории не добавлены. Скорость на реальной многолетней базе не измерялась; физический upgrade старого production APK и реальная база владельца отдельно не проверялись.

## Проверки

InventoryRecordMigrationTest покрывает IR01–IR05:4legacy версии, rollback каждой startup записи, no-op installer gate, сохранение складских фактов/ревизий, replay, restart generation guard; все7writes fallback promotion+Fix, lost reply без повторной фиксации; immutable old rows после Finish; disk-backed reopen, legacy/new native backup validation, encrypted roundtrip и replay; >2MiB синтетическая история, missing/mixed/invalid ordinal без удаления данных.

InventoryClosingRepositoryTest расширен с3 до4write checkpoints для новой отдельной history-записи; corruption test портит именно row и сохраняет проверку отказа без reset. Остальные tests используют прежние use cases. Результаты команд и фактические counts — harness/build-log.md; наличие тестов не заменяет их прохождение. UI/реальные Telegram/backend/печать не запускаются.

Локальные результаты15.11.2026:32адресных и348полных API36 data tests,548JVM tests, lint/debug/test APK, preflight/diff check — passed. Полные команды/логи и ограничения — harness/build-log.md. Kotlin/test code после этих прогонов не менялся.
