# A17 — блокирующие мосты и границы авторизации

Итерации A17.1/A17.2,16.11.2026, после A11; локальные изменения поверх fd9773a. Контракт не меняет правила кассы, роли, суммы, HTTP/SSE маршруты, Telegram payload/journal keys, Room10 или backup. Используются mpos-phase/mpos-domain. Источник поведения — pinned Web1682c883: android-network.js (асинхронный transport/event stream), shifts.js (Telegram после сохранения смены), плюс утверждённые позднее native протоколы. Нет обновления библиотек или backend.

## AB01 — короткая авторизация чтения

AdminSession.readAuthorized допускает чтение под коротким session mutex и сохраняет исходный AdminAuthorization. Само read-only чтение/вычисление идёт без удержания mutex. Перед выдачей результата снова проверяются cancellation, тот же session instance и generation. Logout не ждёт большого отчёта; logout→login не делает старый отчёт допустимым. Мутации по-прежнему используют authorized/adminTransaction до durable commit: это правило не ослаблено. Метод внутренний и не допускает побочных эффектов в read callback.

SalesReportRepository проверяет native recovery blocking перед захватом, после чтения и перед возвратом. DB instance закреплён в repository; восстановление выбирает новый dataset после перезапуска и не перепривязывает старый reader. ReportViewModel сохраняет serial/permit guards и очистку при logout. Нельзя считать возвращённый объект разрешением на будущую публикацию: UI/export отдельно проверяют актуальную эпоху.

## AB02 — согласованный снимок и расчёт

captureSalesReport получает одной Room transaction события периода, originals возвратов, исторических сотрудников, денежные проекции смен, складские факты, архивный count и складской accumulator. После закрытия transaction декодируются чеки, проверяются суммы/снимки, строятся исторические рецептурные строки, группировки, тренды, reconciliation и итоговая оценка склада на Dispatchers.Default. Возвращённая suspend calculation не читает DB/настройки и не пишет данные. По крупным receipt/refund циклам проверяется cancellation текущего вычисления.

readSalesReport остаётся совместимым внутренним wrapper для test/legacy callers со своей внешней transaction. ownerPanorama теперь также захватывает persisted shift/номер/границы/данные одной transaction, а полный расчёт выполняет после её закрытия; администратором не притворяется. Автоматический отчёт защищён dataset/settings guard перед отправкой, а не сессией кассира/админа.

Складской ledger намеренно продолжает потоковое накопление внутри snapshot: все движения нужны для exact completeness и legacy unit resolution. Перенос raw ledger в список вернул бы проблему A02 с памятью. Его finish/grouping/valuation вынесены из transaction. Нет обещания отсутствия длительных read transactions; checkpoints потребуют отдельного проекта. Не добавлено вложенных adminTransaction/Room transactions.

## AB03 — suspend подготовка Telegram

TelegramDelivery.send принимает suspend message callback, сериализует отправки coroutine Mutex вместо synchronized monitor. Runtime больше не вызывает runBlocking ради dashboard/номера/аналитики внутри callback. Пока отправка ожидает DB/другую корутину, monitor и отдельный заблокированный runBlocking thread не удерживаются. Подготовка остаётся ленивой: sent/unknown/rejected/not-due задания не строят PDF повторно. Mutex сохраняет прежнюю последовательность общего dispatcher; отменённый waiter ничего не отправляет.

Cancellation до durable sending marker не создаёт отправленное/неопределённое задание. Cancellation из транспорта после marker сохраняет unknown и пробрасывается, автоматического повтора нет. Свежий beforeSend guard проверяет settings/dataset/recovery blocking после тяжёлой подготовки, до marker и I/O. Guards добавлены для групповых сменных отчётов, owner PDF, ТТН и инвентаризаций. Смена/остатки уже committed и не откатываются из-за Telegram.

Синхронный HTTP transport пока остаётся: уже начатую отправку нельзя отозвать. Mutex удерживается на время её I/O, как и прежде; ожидание coroutine cancellable, повтор/unknown journal не меняются. Долговременный outbox смен относится к A04.

## AB04 — ordered SSE и backpressure

OrderEvents использует один lazy bounded parser для прежнего synchronous read и нового producer. OrderStream.read принимает suspend consumer. channelFlow с buffer2 сохраняет порядок, не отбрасывает/не conflates сообщения; при медленном consumer producer приостанавливает send и чтение следующих событий. Размер строки/события, CR/LF/BOM, игнорирование незавершённого frame, HTTP timeout/headers/reconnect metadata прежние.

Socket execute/read остаются на Dispatchers.IO. Независимый cancellation child закрывает Call, в том числе когда producer ждёт read либо полный channel. При ошибке чтения уже полученные корректные frames доставляются по порядку, затем consumer получает ошибку для reconnect. Consumer failure/cancellation прекращает соединение и отбрасывает неподтверждённую очередь; reconnect восстанавливает актуальное состояние по прежнему протоколу. DB-интеграция обрабатывает события одним consumer, без runBlocking в OkHttp callback. Старые configuration/job guards A11 сохранены. Это не durable event queue и не гарантия событий после смерти процесса.

## AB05 — проверки

Адресные regression IDs: AdminSessionTest (read/logout/login/cancel/lock admission плюс прежняя commit-защита); TelegramSuspendDeliveryTest (suspend preparation/cancel/waiter/dedup/revoked guard/unknown); OrderStreamCancellationTest (cancel active socket, bounded read-ahead при медленном consumer, порядок20frames, consumer failure/response close, drain корректных frames перед ошибкой producer). Сеть подменена fake interceptors/pipe.

SalesReportRepositoryTest сверяет новый результат с frozen LegacySalesReportOracle, включая вычисление captured report после изменения и закрытия DB; отдельный Room latch проверяет logout во время заблокированного чтения и отклонение старого результата после нового login. Прежние report/warehouse/owner tests проверяют исторические цены/рецептуры/возвраты/DST/cutoff. Точные команды и результаты — harness/build-log.md; описание теста не означает passed.

## Последовательность A17

AB01–AB05 описывают первую итерацию. Оставшиеся после неё cancellable JSON HTTP и remote credentials реализованы в A17.2/AB06–AB08 ниже. Описанные выше ограничения синхронного JSON относятся к A17.1 и заменены AB06. Physical thread traces/p95/lock-wait/battery/production server и ручная UI-проверка остаются отдельной приёмкой; проценты ускорения не заявлены. Никаких commit/push/release.

## A17.2 / AB06 — отменяемые JSON HTTP

16.11.2026, продолжение AB01–AB05. BackendHttp.json/check/checkEvents и TelegramTransport.send теперь suspend. Общий core/network/CallResponse.consumeResponse использует enqueue+suspendCancellableCoroutine; cancellation вызывает Call.cancel как до headers, так и во время чтения body. Response полностью потребляется/закрывается до resume; поздний response закрывается и не публикуется отменённому caller. Coroutine worker не ждёт blocking execute. Default BackendHttp adapters используют общий OkHttp dispatcher/connection pool; configured timeout clients через newBuilder сохраняют этот pool, custom test clients не подменяются. OkHttp callback по-прежнему читает/проверяет ограниченный body; это не устраняет DNS/системные или CPU затраты.

Сохранены request methods, URL/headers/body, запрет redirects/авторетраев, timeouts, JSON limit1MiB и Telegram response limit64KiB. OnlineOrderTransport/OrderDirectory/DeviceTelegramSettings/BackendPublication переведены на suspend без протокольных изменений. SSE остаётся собственным streaming transport AB04. CancellationException пробрасывается в BackendHttp/TelegramHttpTransport, publication photos/tariffs/availability, best-effort Runtime acknowledgement и проверке подключения; она не становится «частичным успехом» или ошибкой с последующим действием. Тестовые SAM/callers переведены на coroutines без удаления assertions.

TelegramDelivery сохраняет AB03 marker: после начала отправки cancellation =unknown, автоматического retry нет. Если отмена произошла после sending, но до фактического enqueue, состояние всё равно консервативно unknown; это не доказательство, что Telegram что-то получил. Известный успешный ответ и подтверждённый journal сохраняются как sent. Backend online/loyalty commands сохраняют durable intents и собственные исходные idempotency keys. Закрытие socket не отменяет уже выполненную сервером операцию.

## A17.2 / AB07 — remote authority lease

AdminSession.remoteAuthorized и withBackendCredential регистрируют отдельный child Job под коротким mutex, проверяя исходную generation. Сеть/ожидание ответа проходят без session mutex. Logout и успешный повторный login отменяют все зарегистрированные remote jobs, очищают временные CharArray credentials и мастер-копию/состояние сессии по прежним правилам. Регистрация использует identity key: очистка изменяемого CharArray не меняет hash записи и не мешает её удалению. Caller cancellation/failure/success всегда очищают копию и снимают регистрацию; финальное ensureActive+generation check не пропускает поздний результат. Новый login не оживляет прежние requests. Обычные adminTransaction/authorized финансовых и локальных writes не меняются.

Подключены администрирование программ лояльности, ручная корректировка и silent удаление нового online order. Для удаления после подтверждённого HTTP короткое локальное after acknowledgement дополнительно удерживает прежний authorized permit: logout выигрывает до него — inbox не скрывается; after выигрывает — локальная запись завершается перед logout. Нет вызова adminTransaction внутри другой Room transaction.

Удалённая корректировка сохраняет исходные requestId/expectedBalance/consentVersion/targetBalance и binding к settings/dataset. После неопределённого ответа пользователь должен обновить данные; автоматического повтора с новым requestId нет. Настройки/recovery проверяются прежними fresh guards; A11 configuration cancellation закрывает HTTP старой Runtime session. Это не distributed rollback: logout может закрыть запрос, который сервер уже применил. Пароль всё ещё временно представлен String/UTF-8 HTTP body по Web-протоколу; стирание CharArray не означает гарантированную очистку всех копий в JVM/OkHttp. Credentials не добавлены в логи, хранилище или backup.

## A17.2 / AB08 — адресные проверки

HttpCancellationTest: отмена до enqueue/headers, отмена чтения тела, close response, отсутствие успеха/автоповтора, Telegram unknown после cancellation и повторного создания dispatcher, logout во время реального fake HTTP, отсутствие local acknowledgement после отменённого silent delete, очистка credential copy. AdminSessionTest: logout не ждёт remote request, новый login отменяет предыдущий lease, обычные writes остаются защищены, uncooperative late result не выдаёт успех. LoyaltyOutboxTest: HTTP отменяется, исходный durable intent/receipt/request body остаются неизменными. Существующие payload/retryAfter/401/403/409/redirect/размер/протокол/restore tests сохраняются.

Локальные проверки прошли:579JVM/46Android tests, затем43адресных и19финальных auth/HTTP tests после refinements. Точные команды и границы evidence — harness/build-log.md. Schema10/identity/native archive/encryption/денежная арифметика/command results/исторические факты не меняются; миграция не требуется. Ранее описанный остаток A17.2 и ограничения sync JSON в AB03 заменены AB06–AB08. Physical thread traces/p95/battery/реальные backend/Telegram остаются отдельной приёмкой. Точный streaming ledger snapshot из AB02 остаётся внутри Room transaction намеренно. Продолжение плана после локальной проверки A17 — M7/A03, отдельно от A16. Без commit/push/release.
