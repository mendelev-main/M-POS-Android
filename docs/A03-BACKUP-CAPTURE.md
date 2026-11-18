# A03 — время блокировки при резервном копировании

A03.1,16.11.2026, M7 после A17, локально поверх fd9773a. Используются mpos-phase/mpos-domain. AGENTS/PLANS/этап07, текущие NativeSnapshotDatabase/NativeBackupRepository/NativeRecoveryPreparation/ProductPhotoStore и pinned Web1682c883 backup.js рассмотрены. Web использует snapshot и отдельные image IDs; native сохраняет свой полный schema10/AES-GCM формат. Импорт Web не возвращается. Ни формат, ни данные при продолжении работы после APK update не меняются.

## BC01 — наблюдаемая граница

Обычный export и protective capture теперь вызывают общий NativeSnapshotCapture с тем же порядком:

1. InstallationGate.write.
2. Administration.session.authorized исходного permit.
3. Room withTransaction: точный клон committed SQL rows/schema/indexes, включая WAL через SQL reader; settings/journals при наличии device context; referencedPhotos, копирование и fsync фото; validate.
4. Освобождение Room/session/gate; архивирование, шифрование и SAF идут по прежнему протоколу.

A03.1 **не сокращает блокировку**. Изменение wiring устраняет дублирование обёрток, не ослабляет их. NativeSnapshotDatabase.capture остаётся совместимым для внутренних trusted/test callers. Не копируется live .db в обход WAL; schema/identity/fingerprint/headers/limits прежние. Очередь команд не отбрасывается, protected write не переводится в readAuthorized.

## BC02 — opt-in измерения

NativeSnapshotCapture.observe получает один NativeCaptureMetrics после освобождения всех защитных границ, также при failure/cancel. Нет постоянного logger, event list, UI, файла настроек или телеметрии. По умолчанию observer отсутствует: используется прежний write/authorized путь, без таймеров и trace allocation. Диагностический callback не может изменить успешность/исключение бизнес-операции.

Поля:
- gateWaitNanos / gateHeldNanos — раздельно ожидание и удержание InstallationGate; отказ установки/отмена до admission дают held=0.
- authorityWaitNanos — ожидание session mutex внутри gate; roomWaitNanos — ожидание Room transaction после admission.
- cloneNanos — coherent clone, индексы/внешние device settings/journals если context задан.
- photosNanos — извлечение/проверка references, bounds, копирование фото и fsync.
- validationNanos — финальный integrity/FK/schema/reference/JPEG validation.
- rows/databaseBytes/photoBytes/photoCount — агрегаты; outcome=success/failed/cancelled.

Таймер — System.nanoTime, не wall-clock. Фазы включают завершённые участки; при отказе незавершённая фаза может оставаться0, а gateHeld отражает всё удержание. Не логируются paths/URI/ID/названия/суммы клиентов/keys/passwords/payload/hash копии. Результаты не являются измерением p95 или физического планшета.

## BC03 — baseline и регрессии

NativeCaptureMeasurementTest создаёт изолированные Room+photo roots:0/16/64JPEG по600×600 deterministic noise,3захвата на объём. Метрики выводятся как A03_BASELINE с агрегатами. После входа capture в schema query конкурентная пустая gate-write измеряет writerWaitNs: ожидание другой команды без её собственного DB/compute cost. Функциональная продажа проверяется отдельно. Проверяются полнота/байты фото, неизменность logical fingerprint между захватами одного источника и порядок длительностей. В benchmark context=null: external settings/journal стоимость туда не включена. Настоящий device snapshot отдельно проверяется существующими NativeDeviceSnapshotTest/NativeBackupTest.

Синхронизация конкурентных tests через latch/Deferred, без требования «быстрее N мс»: snapshot блокирует реальную sale command, после release продажа/replay дают ровно один чек/списание; captured DB остаётся до продажи. Отдельно edit+cleanup другого ProductPhotoStore instance ждёт завершения snapshot, затем удаляет старый live JPEG, но captured photo остаётся точной копией. Cancel waiting gate и missing photo failure освобождают защиты, не переписывают исходную DB.

InstallationGateTimingTest проверяет отдельные wait/hold, отменённого waiter, отказ при prepare/update, освобождение после исключения и диагностический callback failure. Source mutations/receiving/stock rules/schema не меняются. Точные команды/результаты — harness/build-log.md; benchmark числа — evidence A03, не speedup claim.

## BC04 — проект persisted photo pinning (следующий этап, не реализован)

Проблема: ProductPhotoStore.lock сейчас **на экземпляр**, cleanupPhotos защищён Room transaction. Если отпустить Room до copy, другое store instance может удалить отвязанный JPEG старше24часов. Возраст файла, current product references и in-memory set сами по себе не защищают копию при kill/restart.

Предлагаемый порядок:

1. Gate → session permit → Room read/clone. Зафиксировать immutable target database.sqlite тем же typed SQL способом. Собрать references из target products **и editor_drafts**, не из повторного live snapshot. Settings/journals остаются в том же capture контексте. Проверить schema/bounds/refs.
2. Пока Room/барьер ещё удерживаются, записать durable pin manifest для media root/dataset: версия, случайный capture ID, bound staging owner, process/session owner, набор photo IDs. Manifest публикуется через AtomicFile+fsync родительского каталога до release. Существующие файлы immutable по ID; prepare публикует только новые UUID. Отказ manifest =отказ capture без ослабления барьера.
3. Cleanup каждого store instance обязан читать этот registry и объединять live refs+все незавершённые pins. Нужна единая блокировка **по canonical media root**, а не instance lock; lock order Room → photo registry. Pin release не должен брать Room/gate, удерживая photo lock. Неизвестный/повреждённый manifest =fail closed: не удалять фото, а не считать пустым набором. Нужна межпроцессная сериализация файла либо доказанный single-process контракт.
4. После durable pin и завершения clone отпустить Room/session/gate. Copy/fsync фото, complete validate, logical fingerprint/архив/шифрование выполнять из target+зафиксированного reference set, с прежними cancellation/generation/recovery guards. Bounds/checksums/JPEG проверяются; current source не подмешивается. Logout/cancel не выдаёт успешную копию.
5. Release pin — только когда копирование гарантированно прекратилось и worker не читает live source. При success staged copy владеет собственными файлами; при cancel/failure partial staging удаляется по прежним правилам, pin снимается durable. Unpin failure оставляет безопасную лишнюю защиту, а не удаляет рабочие фото.
6. Kill до manifest: прежняя граница или disposable staging; kill после manifest: pin остаётся и cleanup защищает фото. Нельзя удалять pin по возрасту/новому PID автоматически. Startup reconciliation должен доказать отсутствие активного owner/staging reader и pending activation/protection dependency. Crash после copy до unpin допускает лишний pin. Reaper/общая retention A16 — отдельно, с reference protocol; финансовые tombstones не удаляются.

Для pin registry не добавлять бизнес-таблицы/менять архив: это device-local coordination metadata. Не включать временные pins в exported business snapshot/runtime journals. Привязка к media root/dataset обязательна при restore; прежнее поколение с pin не удаляется activation/cleanup. В A03.2 потребуется отдельно определить расположение, bounded manifest parsing, файлы отказов и startup fail-closed поведение.

### BC04 — параметры протокола для A03.2

- Размещение: отдельный `backup-photo-pins-v1` внутри конкретного media root, вне product-photos и whitelist runtime snapshot. Один immutable `<capture UUID>.json` на pin; поля `version=1`, `dataset`, `processOwner` (runtime process UUID), `stagingKind=export|protection`, `stagingId` (UUID), отсортированный уникальный `photoIds`. Абсолютные paths/секреты/сырые данные не записывать; staging path выводится только из known namespace+UUID.
- Bounded parse: не более1MiB на manifest,5000photo IDs,32published pins на root; строгие ключи/версии/UUID/filename pattern. Предел pins запрещает новый capture с объяснимым отказом, но не разрешает выбросить прежние pins. Избыточные/неизвестные файлы, broken `.bak/.new` или ошибки чтения/lock требуют fail-closed cleanup (без удаления фото). Повреждённые файлы не исправляются молча.
- Сериализация: общий JVM mutex по canonical root плюс OS FileChannel lock на постоянном `.lock` inode. Lock file не удалять/не заменять при release. Registry read/AtomicFile publish/unpin и cleanup deletion сериализуются одним протоколом; cross-instance недостаточно одного instance monitor. Невозможность OS lock/публикации отказывает capture; cleanup не удаляет фото при неуверенности. Не брать Room/session/gate из-под registry lock.
- Clone transaction завершается с fsync закрытого target и staging directory; до release source barrier pin должен быть durable. Bitmap decode/full validate и copy не являются условием доверять новым live references: только захваченный target определяет нужные фото. Выпуск registry не делает незавершённый clone пригодным для восстановления.
- Release проверяет исходный capture owner/ID, завершение source readers; удаление/AtomicFile backup и fsync directory обязательны. Ошибка оставляет pin защищённым/диагностируется. Startup A03.2 **ничего автоматически не unpin-ит**: старые pins продолжают защищать source независимо от возраста, pending restore или нового process UUID. Безопасный reaper — отдельное решение A16; допустимый промежуточный результат — лишние защищённые фото, а не потеря данных.

Эти поля/пределы — проект следующего изменения, не новые файлы текущего APK. После реализации потребуются fault/kill tests вокруг каждого publish/release boundary и запрет передачи pin state через backup/activation.

## Локальный baseline A03.1

Android16/API36 emulator,3samples на объём, JPEG600×600, источник DB0,23–0,27MiB. Device settings/journals исключены из benchmark context, но проверены отдельным regression. Все времена ниже — медианы, не p95 и не физический планшет.

| Фото | Размер фото | Gate held, мс | Writer wait, мс | Clone, мс | Photo copy, мс | Validate, мс |
|---|---:|---:|---:|---:|---:|---:|
| 0 | 0 | 15,051 | 14,787 | 13,536 | 0,234 | 0,809 |
| 16 | 3,96MiB | 28,164 | 27,709 | 10,977 | 15,021 | 1,608 |
| 64 | 15,82MiB | 82,930 | 82,176 | 14,612 | 66,000 | 2,983 |

[Все9samples](evidence/a03-capture-baseline-2026-11-16.json). Writer wait включает scheduler wakeup после сигнала schema query, поэтому не обязан быть меньше held. Переносятся прежде всего photo copy/validate, а не создаётся обещание нулевой задержки.3JVM timing tests и15Android backup/photo/concurrency/protection tests прошли; точные команды/ограничения — build-log.

## Порядок оставшейся реализации

- **A03.1 / BC01–BC03:** opt-in baseline/границы/регрессии и BC04 design; текущая итерация.
- **A03.2:** реализовать durable pin registry и подключить все cleanup paths, сохраняя прежнюю блокировку; tests двух instances/concurrent pin+cleanup, malformed manifest, fail write/fsync/release, restart/kill boundaries. Не смешивать с A16 GC.
- **A03.3:** только после A03.2 вынести photo copy/validate за barrier; повторить те же baseline scenarios и полноценный backup/restore/protection/rollback/process suite, concurrency sale/photo edit/cleanup/cancel/logout/restore. Сверить logical fingerprint/все фото с oracle.

Остаток: SQL clone сам остаётся O(всей DB); его нельзя объявить коротким по определению. Будущий выигрыш зависит от доли photo I/O/validate, измеряется на том же workload. Пока pins отсутствуют, не освобождать gate/session/Room раньше прежнего момента. Никаких push/release/новой data migration в A03.1.

## A03.2 — BC05–BC08: durable photo pins

17.11.2026. BC04 реализован в PhotoPinRegistry и подключён через ProductPhotoStore.pin/cleanup и NativeSnapshotDatabase.capture. SQL clone, фото, validate и release **по-прежнему внутри прежнего Room/session/gate barrier**. Это подготовка A03.3, не заявление об ускорении. Existing app data/schema10/archive/identity/encryption/financial commands не мигрируются.

### BC05 — publish и ownership

Registry `backup-photo-pins-v1` расположен в canonical media root. Immutable manifest имеет UUID filename и strict fields: version1/pinId/dataset/processOwner/stagingKind/stagingId/photoIds/checksum. Export/protection передают исходный staging UUID и текущий dataset/process, DIRECT предназначен для trusted internal snapshots/isolated fixtures и не даёт права автоматически удалять staging. Новый lease публикуется только после проверки всех source photos, AtomicFile write+explicit fd.sync, finishWrite/read-back equality и fsync registry directory. Пределы:32pins,5000refs,1MiB manifest; directory traversal прекращается на превышении лимита без материализации произвольного списка entries. Строгий BackupJsonParser отвергает duplicate keys, неправильный UTF-8, неизвестные поля/версии/owners/ID/порядок refs. SHA-256 checksum связывает строго типизированные owner/ID/отсортированные refs с domain separator и NUL-delimiters (NUL недопустим в полях); повреждение ссылки даже при валидном JSON останавливает cleanup. Это checksum, не подпись против владельца доступа к private files. Фото immutable по ID; registry не хранит их содержимое или secrets.

Сериализация — weak per-canonical-root JVM monitor (не растущий журнал root locks) +FileChannel.tryLock на постоянном `.lock` inode. Busy/ошибка OS lock отказывает capture/останавливает cleanup вместо бесконечного ожидания Room writer. Lock order остаётся gate→session→Room→instance/registry→OS; из registry не вызываются Room/gate/session. `.lock` не удаляется при unpin. Symlink manifest/directory/lock/source photo не принимаются.

### BC06 — cleanup и lifecycle

ProductPhotoStore.cleanup каждого экземпляра выполняет удаление под тем же root/OS lock с union(live refs, all durable pins). Metadata uncertainty/busy lock/unknown `.new/.bak`/malformed manifest означает **никакого удаления**; полезный каталог не становится неработоспособным из-за cleanup. Недавние preparations/draft refs по-прежнему защищены прежними правилами.

Snapshot пинит точные refs из клона: и products, и editor_drafts. Lease.use снимает pin только после закрытия source streams и завершения/ошибки copy/validate. Release сравнивает полный исходный owner/record, удаляет только свой manifest, fsync-ит directory; повтор close безопасен, определённый отказ можно повторить тем же lease. Ошибка release не выдаётся за успешный capture. Если capture упал после durable publish до получения lease либо процесс погиб, pin остаётся. Неполный publish может оставить `.new`; cleanup тогда сохраняет все фото. Перед фактическим release readers уже остановлены, поэтому ошибка directory fsync после удаления не создаёт читающего worker без защиты; pin при power loss может вернуться, это безопасная лишняя защита.

Startup не удаляет pins ни по возрасту, ни по новому process UUID. Реестр не экспортируется через native archive/runtime journals; при restore его refs не смешиваются с новым generation. Общая retention/reaper A16 не вводится. После32неподтверждённых pins новые backup могут отказываться; касса продолжает работать, существующие protections не выбрасываются. Нужна отдельная безопасная диагностика/reconciliation перед будущим reaper. Photo-root directory scan/JSON reads добавляют ограниченные metadata затраты к cleanup/capture; физический overhead отдельно.

### BC07 — fault/concurrency regressions

PhotoPinRegistryTest проверяет новые instances/root aliases, параллельные pin+cleanup, чужой root, строгую форму/bounds/UTF-8/symlinks/unknown partials, busy OS lock,32pin limit без eviction, publication faults writing/written/committed/published, release retry и changed owner, product+draft snapshot refs, отсутствие registry в archive и сохранение существующего чужого lease, failure/cancellation после publish без ложного success. Прежние NativeBackup/DeviceSnapshot/RecoveryPreparation/CatalogPhotoSession/CaptureMeasurement проверяют общий продакшен-путь без изменения scope/содержимого.

### BC08 — process interruption adapter

В test APK добавлен явный PhotoPinProcessFixture, включаемый только instrumentation args `photoPinMode/Fixture/Phase`. Seed останавливается в checkpoint `written` или `published` **с удерживаемым OS lock**. Host останавливает только debug fixture process через am force-stop, без очистки userdata, затем новый verifier process проверяет другой process UUID, освобождение OS lock и cleanup. После written ambiguous `.new` сохраняет и pinned и unrelated photo; после published сохраняется pinned, unrelated можно удалить. Fixture имеет собственный случайный private root и удаляет только его после verify. Это реальные process kills на двух критических границах; не физическое выключение питания и не полный kill matrix всех инструкций/fsync.

Точные команды/results — harness/build-log.md. A03.2 не меняет startup generation selector, source SQL/историю/стоимость/остатки или формат backup. Следующий этап A03.3 вынесет copy/validate за barrier только после прохождения BC05–BC08. Повторённые A03_BASELINE этой итерации характеризуют уже pin-enabled serialized capture и не заменяют исходный baseline A03.1.

### Локальная проверка A03.2

9адресных JVM tests, сборка/lint и25Android tests прошли; после добавления checksum весь25scenario набор повторён на последней APK. `python3 scripts/verify-photo-pins.py --serial emulator-5554 --output <private-log-dir>` подтвердил written/published force-stop→новый verifier process; оба повторены после checksum. Seed instrumentation намеренно прерывается, passing evidence — отдельные verifier markers, а не отсутствие ошибки у seed. Команды/timing — build-log. [9pin-enabled serialized samples](evidence/a03-pins-serialized-baseline-2026-11-17.json) сохраняются для сравнения A03.3; исходный A03.1 baseline не заменён.

## A03.3 — BC09–BC12: detached capture

17.11.2026. Ordinary export и protective capture используют двухфазный NativeSnapshotCapture; final activation target-at-confirm намеренно остаётся на serial NativeSnapshotDatabase.capture под своим атомарным prepare/session/Room барьером. Ни финансовые команды, ни source/write seal/generation selector не переписаны.

### BC09 — короткий barrier и владение lease

В исходном gate→session→Room порядке остаются typed SQL clone всех committed rows/schema/indexes/settings/journals, закрытие и explicit fd.sync **изолированного target**, fsync staging directory, reference/bounds checks и durable photo pin. Live .db/WAL через raw fd не копируются/не открываются. `pinSnapshot` возвращает PinnedSnapshot: target database, точный набор IDs/байты, directory и lease. SQL source/metadata повторно после release не читаются.

Cancellation при выходе Room тоже покрыта cleanup: lease сохраняется в локальной переменной до возврата через suspension boundary, а наружный wrapper владеет им до освобождения gate. Если publish неопределён и lease не был возвращён, сохраняется прежний fail-closed orphan pin. Нет передачи неприкрытого reference set между чтением source и pin publication.

После возврата Room/session/gate фото копируются по immutable IDs с32KiB buffer, fsync, прежними ограничениями и полной validate из собственного target. Новые продажи, карточки, draft или cleanup не подмешиваются в snapshot. Pins сохраняются до закрытия readers и окончания copy/validate; первичная ошибка/cancellation не маскируется ошибкой release (та добавляется suppressed), release failure не объявляет success. Final короткая authorized check выполняется после успешного unpin и перед выдачей files.

### BC10 — lifetime/cancellation/resources

Перед admission, после release, между read chunks и до/после validate проверяются coroutine cancellation, исходный session instance/generation, AppDataset recovery blocking и dataset ID при device context. Additional guard внутреннего adapter не заменяет эти проверки. Logout не ждёт photo I/O; старый permit после повторного login недействителен. Синхронный read/fsync/validate может закончить текущий системный шаг до следующей проверки; это не гарантия немедленной остановки OS I/O. Validate теперь не блокирует кассу, но не превращён в новый streaming validator.

Semaphore2 ограничивает detached capture workers до clone/pin admission и удерживается до cleanup; ожидающая третья операция не держит gate/session/Room и не создаёт pin. Отмена в очереди не занимает slot навсегда. Архивирование/encryption/SAF после capture сохраняют прежнюю authority/read-back модель; disk lifetime/budget A05 не решается этим semaphore. Snapshot — на момент coherent clone, не обещание включить продажи, завершённые позже, пока копируются фото.

Activation final recheck остаётся serial: там проверяется protection fingerprint и устанавливается journal/write seal в одном барьере. Освободить его ради копирования — отдельная недопустимая подмена атомарности. При обычной подготовке protection конкурентная продажа после clone допустима, но позднее apply обязано отклонить stale target по прежнему fingerprint; это проверяют NativeActivationTest.

### BC11 — тесты и baseline

NativeDetachedCaptureTest: остановленный checkpoint copying/validating не блокирует реальную SaleRepository.commit/replay, Room/photo edit/cleanup и admin operations. Frozen serial oracle fingerprint/все product+draft JPEG bytes совпадают; live sale/новые фотографии остаются в live dataset. Проверены cancel, logout→login, revoked dataset guard,2active+cancelled queued worker, release failure и сохранение primary cancellation. Существующие capture checks адаптированы к тому, что cleanup может завершиться до копирования, сохранив pin; последующая cleanup удаляет фото после release.

NativeCaptureMeasurementTest сравнивает serialized и detached пути на том же source DB/тех же0/16/64JPEG,3samples/mode/volume; порядок mode чередуется. Обоим путям включены одинаковые target fsync/pin/checksum, SQL/фото/валидация, поэтому сравнение измеряет scope gate без подмены данных. Fingerprint обязан совпадать во всех modes. Writer wait — конкурирующая пустая gate command после входа в schema query. Timing thresholds не вводятся, p95/физический планшет не заявлены. Photo phase metric включает reference/pin часть после clone и detached handoff; не следует складывать независимые медианы или трактовать всю фазу как чистый disk read.

### BC12 — process boundaries без сброса приложения

NativeCaptureProcessFixture работает с отдельными UUID/private DB/media/snapshot, а не рабочим dataset. Seed реально force-stop-ится в detached или validating после освобождения source locks. Новый process проверяет другой process UUID, исходные product/stock/no receipts, durable pin/удаление только unrelated фото, наличие target DB и отсутствие success marker. В validating дополнительно проверяется уже полностью скопированный target. Старые PhotoPinProcessFixture written/published checks сохраняются.

NativeActivation/Backup/DeviceSnapshot/RecoveryPreparation/Photo tests проверяют реальные typed WAL, active shift/split/history/commands, protection/fault/rollback/reopen и exact fingerprints. Legacy `scripts/ci/native-restore-e2e.py` здесь **не запускается**: он uninstall-ит debug приложение и использует UI-навигацию. По действующему workflow данные владельца не сбрасываются и UI tests не возвращаются. Это ограничение не выдаётся за прошедший release upgrade/process UI restore. Новый data-only process adapter проверяет именно изменённый capture handoff, без очистки userdata.

Точные результаты и paired measurements фиксируются в harness/build-log.md/evidence после прогона. Scope A03.3 не включает A16 pin reaper/GC, A05 staging/SAF lifetime и A06 allocations; долгий SQL clone и атомарное final restore сравнение сохраняют блокировку. Следующая очередь после A03 — A16, сначала read-only reference inventory.

### Результат A03.3

Финальный прогон:9адресных JVM tests,44Android tests (включая весь NativeActivationTest), build/lint passed. Реальные process interruptions: detached/validating для нового handoff и written/published для pin protocol —4новых verifier processes, без clear/uninstall userdata. По расширенной проверке найден и исправлен отказ пустому media root: при **нулевом** reference set возвращается no-op lease без создания registry; непустые refs сохраняют все проверки, existing unknown pins/cleanup не очищаются. Source tables/archive не изменяются.

Парные медианы того же прогона,3samples/mode/volume:

| Фото | Фото, MiB | Gate serial, мс | Gate detached, мс | Writer serial, мс | Writer detached, мс |
|---|---:|---:|---:|---:|---:|
| 0 | 0 | 10,719 | 9,501 | 10,347 | 9,213 |
| 16 | 3,96 | 30,631 | 13,171 | 30,125 | 12,774 |
| 64 | 15,82 | 86,778 | 18,029 | 86,301 | 17,750 |

[Все18paired samples](evidence/a03-detached-paired-2026-11-17.json). Это gate scope comparison, не обещание ускорения всей export/encryption/SAF операции. Сравнение с отдельными старыми запусками не используется как причинное доказательство: host load/JIT/debug I/O различаются. Stopwatch thresholds/новых performance release gates нет. A03 runtime scope закрыт локально; SQL clone/final atomic restore, A05/A06/A16 и физическая/ручная приёмка остаются по своим контрактам. Точные команды/исходные отказы/пределы — build-log.
