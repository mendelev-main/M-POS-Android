# A16 — диагностика места перед очисткой

## A16.1: границы

Первая итерация A16.1 — только opt-in read-only инвентаризация; API затем расширен read-only наблюдением владельцев в A16.2a (ниже). Ни один результат не разрешает удаление: `cleanupAuthorized` всегда `false`. Нет фонового сканирования, нового UI, миграции, TTL, очистки истории, pin reconciliation или изменения восстановления. Это native-инфраструктура; аналога в pinned Web не требуется.

Вызовы: `NativeStorageDiagnostics(context).inspect()` при активной административной сессии либо `NativeRecoveryAccess.storageInventory()` внутри авторизованной команды. Второй метод отделён от старого `inventory()`: старый проверяет архивы и создаёт staging, новый этого не делает. Диагностика работает на IO, проверяет отмену/поколение административной сессии во время обхода и перед выдачей результата через `readAuthorized`; не держит session/installation/Room/photo mutex во время сканирования. В штатные команды кассы вызов не добавлен.

## Что измеряется

Только managed private roots текущего Android-процесса: `files`, `databases`, `no_backup`, `cache`. Включены DB/WAL/SHM по именам файлов, фото, staging, все поколения native activation, protection/prepared archives и операционные журналы. Settings/outbox/inbox/зашифрованные файлы — только stat, без расшифровки. SAF-экспорты, внешнее хранилище, APK, code cache, shared preferences и Keystore не входят; это не полный отчёт Android Storage.

Отчёт содержит количество файлов и логические байты по area/поколению/protection/prepared/группам журналов и staging. Hard links считаются по каждому имени, sparse/сжатие/выделенные дисковые блоки не измеряются. Суммы не означают объём, который можно освободить. При неполном обходе — нижняя граница наблюдённого объёма, не ноль для недоступных данных.

Ограничения:100000 entries, глубина24,2048групп/metadata records,8192байта на recovery manifest. DirectoryStream обхода ограничен этими пределами; содержимое архивов/DB/фотографий/журналов не загружается. Переполнение счётчиков останавливает соответствующий обход с `LIMIT`. Символические ссылки (включая предков) не обходятся; невычитанные файлы/special files/depth limit явно отмечены. Отсутствующие roots не создаются.

## Связи и неопределённости

- Известные recovery JSON читаются строгим существующим parser: duplicate/unknown keys, версия, UUID, SHA256 field format; запись active дополнительно сверяется с digest generation record и наличием DB/media directory.
- Наблюдаемый disk-active → generation; generation → prepared/protection; prepared → protection; pending → old/next. Проверяется наличие ожидаемых payload-файлов, но не их содержимое/валидность архива. Повреждённые/missing references отмечаются отдельно.
- Отсутствующий active при существующих поколениях не выбирает поколение автоматически. `disk-default → legacy` — только наблюдение отсутствия указателя при полном обходе, не проверка startup seal или текущего процесса.
- `.bak/.new` activation metadata — `ATOMIC_SIDECAR`; даже повреждённый обнаруженный pending — `PENDING_ACTIVATION`. Никакого `AtomicFile.openRead`, ремонта, rename/delete. Файлы меняющиеся между stat/read отмечаются `CHANGED`; это не гарантирует обнаружение всех конкурентных изменений.
- В исходном A16.1 реестры photo pins отмечались `PIN_OWNER_UNVERIFIED` без чтения manifests. A16.2a читает manifests по существующему строгому codec, без OS locks; при неопределённости по-прежнему удерживается весь соответствующий media scope/generation. Нельзя считать старый UUID или отсутствие процесса доказательством ненужности.
- Все защиты, preparations, поколения и журналы сохраняются независимо от обнаруженных входящих ссылок. Orphan/missing references — сигнал для следующей проверки, не кандидат на удаление.

Результат не содержит абсолютных путей, неизвестных имён файлов, customer/employee payloads, токенов, содержимого архивов, credential hashes или исходных exception messages. UUID в ссылках — только строгие служебные UUID. Не записывать дополнительно raw metadata/пути в production logs.

Обход не является согласованным снимком: export/restore/продажа могут менять диск параллельно. A16.1 не использовал `AppDataset`; A16.2a только наблюдает уже выбранное в памяти поколение, без initialize/ремонта указателя. Ни одна итерация не является reachability proof для GC. До GC потребуется повторная проверка под отдельным протоколом ownership/activation.

## Acceptance

| ID | Критерий | Автопроверка |
|---|---|---|
| SI01 | Размеры и группы без изменения исходных файлов/mtime; missing roots не создаются | JVM exact-byte fixture; Android isolated service |
| SI02 | Active/prepared/protection/pending references; malformed/digest/missing payload/atomic sidecar без ремонта | JVM manifest fixtures; Android corrupt pending/sidecar |
| SI03 | Bounds, symlinks, cancellation, pin uncertainty, отсутствие секретов в report; cleanup всегда запрещён | JVM negative fixtures |
| SI04 | Только admin/read admission, stale/logout отказ; data-only API Android16 | Android isolated service |

SI01–SI04 implemented locally, адресные проверки2026-11-17:14JVM/2Android passed, assembleDebug/assembleDebugAndroidTest/lintDebug/preflight passed. Фактические команды и результаты — `harness/build-log.md`. Нет автоматической UI-проверки или обещания физического performance improvement на этой итерации.

## Следующие части A16

1. A16.2 — owner/reference proof: процессный selected dataset, manifests всех staging/export/protection, pin owners и временные lease; coherent повторная проверка при активации, журнал решения. Учитывать неизвестные версии/потерю доступа/fail-closed, не полагаться на возраст.
2. A16.3 — только доказанно ненужные staging с durable deletion manifest, ограниченной работой и запретом pending activation. Финансовая история/result/audit/tombstones без отдельной политики сохраняются.
3. A16.4 — crash/restart после каждого шага cleanup/rollback/restore; потеря прав/отмена/гонка нового backup, доказательство сохранности активного и защитного поколения. Только после этих проверок включать очистку.


## A16.2a — наблюдение владельцев и отказ от TTL-only удаления

В `NativeBackupRepository` убрано удаление соседних staging каталогов старше суток при запуске export/inspection. Возраст не доказывает, что другая операция закончена. Закрытие своей операции по-прежнему удаляет только свой UUID stage в `finally`; опубликованные protection/prepared не удаляются. Старые/неизвестные каталоги временно сохраняются до отдельного безопасного GC; это осознанно может увеличить занятое место после прерванных процессов.

`StorageOperations` — ограниченный128операциями процессный реестр lease, без I/O под его коротким monitor. Export/inspection и recovery temporary зарегистрированы **до mkdir**, lease освобождается **после** своего cleanup/публикации. Никакого нового формата архива, DB миграции или startup worker. Защита covers работу после освобождения photo pin (формирование/проверка/шифрование/SAF). Исторические/незарегистрированные stage сохраняются как `UNPROVEN`, процессный lease не выдаёт разрешение на удаление.

`PhotoPinRegistry.inspectReadOnly` переиспользует strict bounded codec/checksum/owner/reference validation. Нет `locked()`, создания `.lock`, `AtomicFile.openRead`, ремонта или удаления pin. Decode ограничен32manifest globally на отчёт (не более32MiB входа,5000refs/manifest по старому codec), включая неуспешные попытки. Известны только registry непосредственно в legacy files root или generation root; неизвестные расположения не читаются и остаются неопределёнными. Занятый OS lock не мешает наблюдению, но результат не даёт полномочий обходить этот lock при изменениях.

Отчёт дополняется:
- `process-selected` из уже инициализированного `AppDataset.storageObservation()`, отдельно от `disk-active/default`; неизвестное или несовпадающее состояние явно отмечается. Сам вызов не инициализирует AppDataset и не открывает базу.
- `export-stage/UUID` и `recovery-stage/UUID`: есть ли соответствующий lease в текущем процессе. Неизвестные injected/custom paths не угадываются и не раскрываются.
- Pin UUID → фактический media scope + заявленный stage. `LIVE_STAGE` требует совпадения текущего process UUID, dataset физического scope, kind и точно зарегистрированного stage. `DIRECT_UNPROVEN` и `UNPROVEN` сохраняются. Photo IDs и process UUID не выводятся, остаётся только количество refs. Неверный dataset scope отмечается `INVALID_PIN_SCOPE`.
- Снимки реестра до/после, revision изменяется и на register, и на close. Даже операция, успевшая начаться и закончиться между снимками, даёт `CHANGED`; также сравнивается process selection/recovery blocked. `ownersUnchanged` относится только к этим наблюдениям, не ко всем файлам/продажам/процессам.

Наличие live lease — свидетельство использования; отсутствие lease (особенно после kill/restart) **никогда не свидетельство освобождения**. Неполный traversal не вызывает чтение pin registries. Неизвестные версии, .new/.bak, corrupt checksum, symlinks/недоступность/лимит сохраняют неопределённость. Неконсистентный отчёт не превращается в список файлов для удаления. Другие процессы и direct snapshots не угадываются по PID/возрасту.

| ID | Критерий | Проверка |
|---|---|---|
| SO01 | Целый жизненный цикл export/recovery stage; нет age-only удаления | JVM lease lifecycle, Android old/live stage + backup/recovery regression |
| SO02 | Строгие pins/current owner/scope/stage, no-write при busy lock, bounds и uncertainty | JVM owner/checksum/foreign/direct/scope/budget fixtures, Android durable pin |
| SO03 | Process selection отдельно от disk, before/after fencing без повторной инициализации | JVM mismatch/unknown/recovery/transient epoch fixtures, Android API |

A16.2 остаётся **частичным**: реализован наблюдаемый граф владельцев, но не durable ownership/deletion journal и не эксклюзивный reachability proof. Startup recovery cache/custom/untracked staging и старые orphan pins автоматически не согласуются и не удаляются. Для A16.2b требуется отдельный crash-safe протокол с recheck в согласованном порядке activation/lease locks; затем A16.3 GC manifest и A16.4 process interruption matrix. SO01–SO03 локально проверены2026-11-17:24JVM/23Android passed, assembleDebug/assembleDebugAndroidTest/lintDebug/preflight passed. Actual commands/evidence — build-log.
