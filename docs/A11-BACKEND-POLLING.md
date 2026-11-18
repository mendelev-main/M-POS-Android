# A11 — фоновый обмен с backend

Локальная реализация16.11.2026, M6 после A07. Нативные HTTP/SSE маршруты, тела и правила приёма/готовности/оплаты не меняются. Источник: текущие adapters OnlineOrderTransport/BackendPublication и зафиксированный Web1682c883 availability.js (committed writes, event-driven snapshot, server-owned online reservations); поздние утверждённые Web protocol fixes сохраняются. Сервер и библиотеки не обновляются.

## BN01 — общие настройки

BackendSettingsStore.observe/refreshState дают общий StateFlow по пути файла, с initial disk read. Save публикует сохранённые настройки после AtomicFile.finishWrite; отказ/устаревшая ревизия не объявляются успехом. Слабые ссылки удерживают только используемые feeds, без истории конфигураций. Ошибка чтения представляется состоянием без исключения/сырых credentials. Foreground явно перечитывает файл один раз. RestoredDeviceSettings.apply после записи backend-файла явно refresh-ит feed; одинаковая revision не скрывает смену URL/ключа/dataset.

read() остаётся свежим и незакешированным для авторизации, snapshot/backup и guards перед side effects. Runtime больше не создаёт store и не расшифровывает файл в двух двухсекундных циклах. UI/modal/admin checks сохраняют свои fresh reads. Наблюдение сторонней ручной правки файла/FileObserver не добавлено: все штатные writers — save и restore hook; повторное foreground admission перечитывает диск, а любой mutation guard обнаруживает несовпадение/повреждение.

## BN02 — lifecycle и привязка

backendConfigurations объединяет feed и RecoveryRuntime.blocking; usable URL +совпадение выбранного dataset обязательны. collectLatest создаёт сессию на полную неизменяемую конфигурацию: SSE, dirty availability и recovery/Telegram/loyalty timers. Смена URL/ключа/API paths/revision/receiveOrders/dataset и native blocking отменяют старую сессию. Background отменяет все дочерние корутины. receiveOrders=false отключает SSE/availability/heartbeat, но сохраняет recovery ранее принятых заказов и прежние интеграции.

Перед записью подтверждения после ответа HTTP проверяются cancellation и current(s), включая callbacks внутри update. SSE callback повторяет job/current guards после DB reads перед публикацией inbox; reset projection сериализован. Старые jobs остаются привязаны к target/dataset, не переносятся на другую организацию автоматически.

SSE Call.cancel остаётся прежним. Блокирующий BackendHttp.json не превращён в async: уже начатый одиночный запрос может завершаться до timeout после cancellation, его нельзя «отправить назад». Последующий локальный ack/следующий heartbeat шаг защищены guards; неоднозначный результат остаётся для повторной сверки. На этапе A11 это ограничение было отложено. A17.2 теперь заменяет JSON calls отменяемым transport; см. A17-CRITICAL-SECTIONS.md. Остальная логика A11 сохранена.

## BN03 — TEMP online index

BackendReadIndex на primary Room connection внутри transaction строит производную таблицу только активных/незавершённых online записей и записей с неподтверждённым routing. Завершённая readyConfirmed/settled история остаётся в main, но не раздувает этот индекс. Индексы target/status/dataset отбирают ACK/cancel/ready intents; PK receipts.sessionId находит оплаченные заказы, которым ещё нужно подтвердить освобождение резервов. Не выполняется полный JSON scan всей истории на каждом recovery tick. UI activeRecords использует тот же index, сохраняя прежний критерий активности/target.

INSERT/UPDATE/DELETE/REPLACE поддерживают проекцию, включая изменение ID и rollback. JSON routing защищён json_valid/shape; некорректный routing включается для полного decode/проверки, а не молча пропускается. После decode повторно проверяются target/dataset/статус: legacy coercion не может отправить чужой orderId. Paid settlement подтверждается реальным receipt, не только флагом paid. Полные данные/история и backup validation не изменены.

TEMP data_version/nonce обнаруживают foreign connection commit и замену primary connection. После reopen/нового Room/dataset — cold rebuild. Данные и индексы не экспортируются в main schema/backup, schema10/identity прежние. Cold build всё ещё O(всей online истории); warm storage/отбор пропорциональны активному набору. Состояние «оплачен, но ещё не readyConfirmed» не нормализуется новой бизнес-миграцией и может сохраняться активным, как раньше.

## BN04 — физическая доступность

Room invalidation только products/recipe_components/stock_balances/workspace_documents. TEMP dirty flags отражают физические поля: id/unit/type/noStockTracking/yield, состав, количество, local sellingBasis/alwaysAvailableOnline, Web basis/source header. Price/name/cost/revision-only edit, current/parked, настройки, историю и online status сами по себе не отправляют availability.

После dirty commit читатель потоково SHA-256 хеширует релевантные значения, а не сохраняет их историю или полный JSON в кеше. Метаданные перечитываются только после их dirty flag. Итоговый fingerprint сравнивается после transaction, поэтому DELETE+INSERT при REPLACE/пересохранении того же рецепта не создаёт ложного изменения. При обычном cart/doc tick достаточно небольшого TEMP metadata lookup. Новый connection nonce заставляет первый snapshot после reopen/foreign writer.

distinctUntilChanged +debounce300ms объединяют близкие изменения. Ошибка чтения даёт unknown token, блокирует heartbeat и повторяет локальное чтение с5–60сек backoff даже без следующей записи в DB. Изменение DB отменяет задержку старого чтения и проверяется заново. Ошибка источника invalidation и начального чтения online projection также повторяется с ограниченной задержкой; cancellation не повторяется. BackendPublication атомарно захватывает WorkspaceSnapshot, local alwaysAvailable flags и token фактически отправляемых данных. Расчёт рецептур и HTTP выполняются вне Room transaction. Он не публикует каталог автоматически и не вычитает POS cart/parked второй раз из server-owned reservations.

## BN05 — retry, unknown outcome и heartbeat

Recovery/loyalty интервалы и backoff сохраняются; Telegram failure остаётся30сек. Worker обслуживается с прежним2сек tick без постоянного чтения backend-settings. 401/403/429 для JSON job retry —60сек, сетевой backoff5–60сек. SSE сохраняет1–60сек exponential+jitter,60сек при401/403 и больший retry сервера, включая sleeping. Ответы и команды Web/remote notifications не переписаны.

AvailabilityDelivery отмечает начало **каждой** отправки через Runtime publication, включая manual/settlement. Unknown/lost response/cancellation не считается подтверждением старого значения, даже если количество успело вернуться к прежнему fingerprint. Автоматический подтверждённый send очищает uncertainty под общим operation mutex, подтверждая возвращённый publication token фактического HTTP body, а не ранее наблюдавшийся сигнал. Новое изменение во время запроса остаётся dirty, включая возврат количества к старому значению. Незавершённая работа не удаляется: paid settlement batches<=100 отмечаются только после подтверждённого полного availability snapshot и current guards.

Heartbeat сохраняет условие минимум15сек между успешными автоматическими sends одной конфигурации. Состояние последних sends/backoff хранится одной сессией для текущей конфигурации и переживает краткий background/foreground; нет повторного snapshot/heartbeat только из-за быстрого переключения. Другой target/configuration начинает отдельную delivery epoch. Heartbeat допускается только после успешного recovery и подтверждённой текущей доступности, как зависимость исходного recovery. Его два HTTP шага дополнительно проверяют guard. Явная кнопка загрузки сохраняет прежнее поведение.

## BN06 — проверки и границы

- BackendPollingTest/OrderStreamCancellationTest: virtual clock/configuration switch/error/dataset/block, cancellation collectLatest, sleeping/auth/429/offline backoff,15сек и краткий resume, dirty mutation/unknown send. SSE использует реальный OkHttp Call с fake interceptor/pipe и проверяет cancel без внешней сети.
- BackendSettingsFeedTest: shared feed/initial decrypt count,100idle reads без новых decrypt, successful/failed/stale save, corruption, equal-revision restore, fresh read authority и redacted state.
- BackendReadIndexTest:1000archived+pending oracle, bounded TEMP row count, actual EXPLAIN ACK/settlement/receipt indexes без SCAN d/i, update/delete/rollback, legacy boolean routing/foreign target, физические flags/burst/debounce, REPLACE metadata/тот же рецепт, transient read retry, foreign connection/reopen. Активные TEMP triggers не нарушают rollback продажи, повтор команды и возврат остатков.
- BackendPublicationTest: fake server применил9, потерял ответ, локально снова10 — uncertainty требует resend10; изменение во время следующего ответа не подтверждает более новый token. Текущие реальные JSON/null/physical payload fixtures сохранены.
- NativeDeviceSnapshotTest: snapshot/validate/restore с уже созданными TEMP состояниями; ранее открытый settings feed видит восстановленную конфигурацию.

Результаты — harness/build-log.md. Реальный backend/Telegram/печать и ручной UI/физический network/battery/Doze acceptance не запускались. Не обещаем проценты ускорения/нулевой idle I/O: остаются timers, небольшие TEMP lookups, fresh mutation guards, Telegram settings read и работа с текущим active set. Системный Doze/убитый процесс не превращаются этим этапом в постоянный background service. Основная касса/остатки/финансовые команды/форматы и encryption неизменны; TEMP storage добавляет bounded-to-active projection и trigger maintenance, cold/foreign rebuild остаётся линейным.
