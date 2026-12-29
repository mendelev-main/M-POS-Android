# 02 — рабочая зона

2026-10-24 владелец авторизовал следующую часть; physical tablet acceptance01/02 позже, не blocker. Используем mpos-phase/mpos-domain, develop без stable release. Источники pinned1682c883: pos-navigation,cart-composition,android-pos-stock/android-safety и соответствующие source-product-stock regressions. Первый02a scope/решения/schema5/границы по docs/WORKSPACE-02A.md. Оплат/parked не включаем; W01/W02/W06 будут частично, без заявления full02.

02a implementation: pure CartEngine/LayoutEngine; current snapshot graph stores only dependency closure, one aggregate RecipeCalculator reserve before rounding. Delta Add/Step read latest in transaction; absolute qty/Clear/layout CAS. Schema5 workspace_documents current/layout + operation_results/audit same DB. Unknown payload does not reset. Shared AppBar/Photo/Tile and wide Dialog folder variant. Saved placement reset lets owner remove a layout reference before catalog delete. Current stock/recipe conflict leaves cart; no financial action.

Local checks:22 pure domain tests cached Kotlin2.1.20/JDK17 (supplemental),4Python/preflight/diff passed.7 pinned source regressions passed. `harness.py android` blocked before wrapper (sandbox ~/.gradle lock; no localSDK). Project Kotlin2.2.21/lint/APK/Room/UI to CI36. Added6Room tests +1Compose scenario, update E2E explicit seed3 tests + cart qty5/total15 survives package replacement. CI pending. Device user-deferred.


CI follow-up0e6dd0b/run40106275939 pending. First4e7d301 checks31JVM/lint/APK pass,6Room/new migrations pass; UI duplicate folder label corrected with Popup-scoped matcher. Schema5 captured from KSP. Tiny reserve underflow regression reproduced before fix and local22 passed after; keep precision validation on decreases as well as increases, not stock-shortage guard on decreases. Main/stable unchanged.


## Итог проверки,2026-10-25

[run40106275939](https://github.com/mendelev-main/M-POS-Android/actions/runs/40106275939), commit0e6dd0b: checks/emulator36 success;31JVM/4Python/lint/assembleDebug,31instrumentation (6workspace Room+1workspace UI), затем3explicit UI seed tests. CATALOG UPDATE PASSED/WORKSPACE UPDATE PASSED/UPDATE E2E PASSED: package1→2, stock8 и current cart quantity5/total15 сохранены. Actual logs и screenshots просмотрены. После tested commit — только docs. Schema5 byte-equal final KSP, включена в0e6dd0b. Не менять main/stable/signing identity. Полная02 ещё не закрыта: parked/ownership/order parameters02b, explicit revalidation02c, fixed-slot drag, count-based folder sizing/config preview/performance и user-deferred physical walkthrough. Следующую часть продолжать по этому контексту, не переоткрывать01/device blocker.

## 02b начало,2026-10-25

Владелец авторизовал продолжение: parked/metadata/reservations. Scope docs/WORKSPACE-02B.md, pinned parked-orders + android-pos-stock/android-safety и storage fault regressions. Room schema5 прежняя; current payload1→2 migrated on initialize transaction (sessionId/createdAt/details), orders registry monotonic; parked:<sessionId> wrapper1/cart2. Atomic park/resume/swap/delete; explicit confirmation for replacing empty prepared details. Current scoped commands carry expectedSessionId (including a previously opened configuration dialog); absolute commands CAS as before. Registry-backed parked revision prevents ABA; snapshots derived reserve per owner, other parked exclude current. Delete guard includes parked dependencies.

Local26domain tests supplemental cached Kotlin2.1.20/JDK17 passed and storage codec compiled with cached JSON. Added6Room tests (reopen/legacy/replay/ownership/concurrent/ABA/aggregate/metadata/swap and injected failure at every transfer write) +1Compose workflow. Native limits/label suffix/order metadata in02B contract. UI uses shared Close/Buttons/Field textarea variant; no payments/print/network. CI36 pending; user-deferred physical acceptance unchanged.


## 02b итог — 2026-10-25

[run40140796798](https://github.com/mendelev-main/M-POS-Android/actions/runs/40140796798), runtime commit091b2f3: checks121011943215 и emulator36 job121011943276 success. 35 JVM tests/0 failures,4Python,lint/assembleDebug;38 instrumentation tests на Android16/API36 и4 explicit UI seed tests перед внешним updater. Реальная установка APK1→2 сохранила stock8, current quantity5/total15 BYN и parked label/type delivery/total5 BYN. Полные metadata отдельно проверены Room reopen и Compose restore, не приписываются внешнему APK assertion. SQLschema5 byte-equal KSP export, migration cart payload1→2 проверена в Room. Signing/publish/production-upgrade skipped на develop.

Просмотрены screenshots order-details/parked-swap/parked-orders: общие Close/buttons/fields/dialogs, читаемые действия без перекрытий в показанных состояниях; форма параметров прокручивается. Полная визуальная/device приёмка не заявляется. После проверенного runtime — только документация. Следующая часть02c: явный пересчёт устаревшего заказа с показом изменений и подтверждением. Fixed slots/drag, count-based folder width, modifier total preview/performance и физическая приёмка остаются открытыми. Main/stable/signing identity не менялись.

## 02c начало — 2026-10-25

Продолжение авторизовано владельцем. Использованы mpos-phase/mpos-domain. Контракт WORKSPACE-02C: explicit current revalidation (parked сначала resume), pure preview и transactional confirm с owner/revision/token/result/audit. Полный before/after и aggregate reserve проверяются заново; неизвестные варианты и fixed→manual требуют исправления строки, не теряются молча. SQLschema5/payload2 неизменны. Native snapshot safety отличается от Web live recipe behavior по принятому контракту. Добавлены5 JVM/2Room/1UI; CI pending. Local cached compiler supplemental; фактический Android blocked до wrapper ~/.gradle lock, SDK отсутствует. Device deferred.


## 02c итог и следующий контекст

Финальный runtime2ce31c2, [run40144720147](https://github.com/mendelev-main/M-POS-Android/actions/runs/40144720147): checks121023650500 success —40JVM/0failures,5Python,lint/assembleDebug. Emulator job121023650607:41/41instrumentation passed (включая2RevalidationRepository+1RevalidationUI);4explicit UI seed tests passed. External updater остановился до Settings: screen.png и window.xml показывают android:id/alertTitle «System UI isn't responding». Quickstep-only recovery корректно не закрыла этот другой диалог. Общий job/run failure, установка APK1→2 в этом run НЕ пройдена. Предыдущие02b updater evidence остаются историей, не доказательством финального02c.

W03/W06 revalidation domain/Room/UI automated tests passed на финальном commit; статус инкремента implemented, full CI gate pending из-за external emulator infrastructure. Не ставить full02/ci-verified/device-verified. Новые повторы после трёх завершённых emulator executions (первая попытка+retry+финальный run; промежуточный40144591508 отменён) остановлены, чтобы не расходовать ресурсы при повторяющемся SystemUI/Quickstep ANR. Android application runtime exception не наблюдалась, но это не доказывает причину системного зависания. Состав noStockTracking виден в review и исключён из warehouse reserve; physical tests deferred пользователем. Нативный пересчёт не меняет SQLschema5/payload2, stock/ledger, main/stable/signing. Дальше: устранить нестабильность disposable emulator/external updater и закрыть его gate; затем оставшиеся UI02 (fixed slots/drag/folder widths/modifier total preview).

## Продолжение — стабилизация CI

Владелец авторизовал продолжение по плану. mpos-phase. Проверен action.yml pinned emulator-runner a421e438: pre-emulator-launch-script/ram-size/avd-name поддерживаются. Гипотеза нагрузки software renderer: PixelC2560×1800/320dpi заменён на1600×1125/200dpi с прежним viewport1280×900dp (61% меньше пикселей), named disposable AVD mpos-ci-api36, RAM3072M/cores2. Это гипотеза, причина ANR пока не установлена. Gate/утверждения/Android36/геометрия в dp не снижаются; SystemUI ANR не закрывается автоматически. На failure собираем lastanr/cpu/mem/events/display.6Python/preflight/diff passed; CI далее. Для workflow push используется уже авторизованный SSH key (проверен GitHub identity), дополнительных прав gh token не требуется.

## 02d UI начало

Независимо от инфраструктурного gate реализуются два документированных UI gaps02: count-based folder width/columns и live modifier/manual total. Источник pos-navigation.js renderPosFolderModal, pos.html611, cart-composition.js updateModifierSelectionTotal. Контракт WORKSPACE-02D; mpos-domain для partial-price preview, commit validation остаётся strict. Fixed slots/drag не объявляются выполненными. Первый local test ошибочно сравнил BigDecimal scale3.50 vs3.5, fixture приведена к canonical, расчёт верен. Итог локальных/CI далее.


## CI gate02c восстановлен

[run40172190371](https://github.com/mendelev-main/M-POS-Android/actions/runs/40172190371), commit3a9a4d0 (runtime приложения прежний2ce31c2): checks121105200829 и emulator36 job121105200646 success.40JVM/0failures,6Python/lint/assemble;41instrumentation+4explicit UI seed. Logs: CATALOG/WORKSPACE/PARKED UPDATE PASSED и UPDATE E2E PASSED, actual package1→2, stock8/current qty5 total15/parked delivery label total5 сохранены. AVD1600×1125/200dpi; screenshot updated-workspace.png имеет1600×1125, просмотрен без системного overlay/перекрытий. Quickstep recovery в логах не вызывался. Это закрывает ранее заблокированный CI gate02c; причина прошлых ANR не доказана, но новая конфигурация успешно прошла сценарий без подавления системных диалогов. Signing/publish skipped на develop, physical deferred.

После этого реализован отдельный02d UI. Финальный runtime da8db71, [run40172821096](https://github.com/mendelev-main/M-POS-Android/actions/runs/40172821096) pending. Не приписывать его новым UI assertions успех run3a9a4d0. Local Android попытка этого продолжения остановилась до wrapper на sandbox ~/.gradle lock (SDK отсутствует); actual Android идёт CI. Fixed-slot/drag/performance/physical остаются открытыми.


## 02d итог, следующий шаг

[run40172821096](https://github.com/mendelev-main/M-POS-Android/actions/runs/40172821096), final runtime da8db71: checks121107096327 и emulator36 job121107097017 success.41JVM/0failures,6Python,lint/assembleDebug;41instrumentation и4explicit UI seed tests passed. Обновлённый WorkspaceUiTest подтверждает live total2.5→3 BYN, strict required-group refusal, folder return/recreate; прежние Room/revalidation/parked regression suites проходят. External updater: actual package1→2, CATALOG stock8, current quantity5/total15 BYN, parked delivery label/total5 BYN сохранены. Signing/publish/production-upgrade skipped на develop.

Screenshots workspace-folder/workspace-configuration просмотрены: компактная папка с1товаром, единые Close/buttons, сумма3 BYN при manual2.50+milk0.50; перекрытий в показанных состояниях нет. Снимки на1600×1125/200dpi, viewport1280×900dp. Это второй последовательный успешный полный run с новой AVD конфигурацией (после40172190371); Quickstep recovery в обоих логах не вызывалась. Причина прошлых ANR окончательно не доказана, системные ошибки не подавлялись. Физическая font-scale/orientation/планшетная приёмка отложена пользователем;4колонки/прочие размеры не объявляются device-verified по одному screenshot.

02c gate закрыт,02d UI в указанном scope ci-verified. SQLschema5/payload2, main/stable/key не менялись. Следующая часть W01: persistent fixed slots и drag с atomic CAS/replay/rollback, пустые места и доступная альтернатива перемещению. Большой каталог/performance/Coil и physical acceptance остаются открытыми. Полный02 не закрыт,03 не начинать автоматически.

## 02e начало — 2026-10-25

Авторизован следующий инкремент. mpos-phase/mpos-domain; pinned pos-navigation различает home fixed5col slots/max20 и category/folder list reorder. Контракт WORKSPACE-02E, native bounded100places и адаптация линейных мест в narrow viewport. Homedoc payload1 создаётся рядом со старыми документами, SQL5/cart2/layout1 без изменений. CAS/result/audit/fault/replay/delete guards; долгий tap/target highlight/edge scroll/cancel/recreate; number-place и прежние step controls. Каталог новых категорий доступен через All categories/search после customized root. Source regression suite и CI далее. Physical отложен пользователем,03 не начинаем.


## 02e итог и следующий шаг

[run40177332732](https://github.com/mendelev-main/M-POS-Android/actions/runs/40177332732), final runtime d53328e: checks121120840559 и emulator36 job121120840445 success.45JVM/0failures,6Python,lint/assembleDebug;44instrumentation/0failures/0skipped, затем4explicit UI seed. HomeLayoutUiTest действительно выполнил long-press root drag, accessible place8, recreate и category drag;2Room tests прошли legacy init/fault/replay/reopen/unknown format/concurrent winner/delete guards. Supplemental36domain tests и442pinned source regressions прошли локально; actual Android local blocked до wrapper ~/.gradle lock.

External updater подтвердил CATALOG/WORKSPACE/PARKED/HOME UPDATE PASSED и UPDATE E2E PASSED: actual APK1→2, stock8/current qty5 total15 BYN/parked delivery label total5 BYN/custom home product slot8 сохранены. Signing/publish/production-upgrade skipped на develop. Предварительный run40176727737/b389b39 также прошёл, промежуточный40177268042 отменён после визуального review для проверки финальных изменений вместе. Final updated-home.png1600×1125 просмотрен: нейтральные empty places, product на месте8, общие кнопки, без системных overlay/перекрытий. Физическая/paired Web parity не заявляется.

02e W01/W06 в описанном scope ci-verified. Room SQLschema5, cart2 и category layout1 прежние; новый home document payload1. Main/stable/signing identity неизменны, релиз не публикуется. Следующий остаток02 — большой каталог/performance/Coil и адаптивность/font-scale/orientation; физический планшет позже по решению владельца. Полный02/device не закрыты,03 автоматически не начинать.

## 02f начало — 2026-10-25

Продолжение авторизовано: perf/адаптивность/Coil; mpos-phase/mpos-domain. Контракт WORKSPACE-02F. On-demand WorkspaceAvailability с shared immutable snapshot/cache, Default tile evaluation/search, indexed layout/components/modifier owners; lazy home picker. Coil3.3.0 pinned, shared application loader16MiB/256px/private File/no network module; docs official API просмотрены, latest не переносится автоматически. Adaptive row/bottom/toggle поwidth/height/fontScale; actual2000Room-fixture и portrait/landscape150% tests +media cache test.38supplemental domain tests passed; CI pending. SQL5/payloads/signing/main unchanged. Физический планшет по-прежнему позже.


## 02f итог — 2026-10-25

[run40184227465](https://github.com/mendelev-main/M-POS-Android/actions/runs/40184227465), final runtime f1639b8: checks121141498494 и emulator36 job121141498649 success.47JVM/0failures,6Python,lint/assembleDebug;47instrumentation passed, затем2explicit scale UI cases и4explicit update seed cases. WorkspaceAvailability on-demand5000 IDs/stock+parked/stale flags; PhotoCache Success→MEMORY_CACHE/16MiB/missing Error;2000products search/Add; portrait+landscape150%/quantity2/total4 BYN проходят. Supplemental38domain tests прошли локально cached Kotlin2.1.20; actual project Kotlin2.2.21 проверен CI. Local Android остаётся blocked до wrapper на sandbox ~/.gradle lock/нет SDK.

Artifact performance.json:2000products,load306ms/search1209ms/add595ms в explicit CI fixture. Это wall-clock action timings на эмуляторе, не FPS/гарантия физических планшетов. workspace-portrait150.png1125×1600 и workspace-landscape150.png1600×1125 просмотрены: общие кнопки/Manrope/navy, portrait переключатель Товары/Заказ, landscape grid+cart, сумма4 BYN и footer доступны без перекрытий в показанных состояниях.

External updater: CATALOG/WORKSPACE/PARKED/HOME UPDATE PASSED и UPDATE E2E PASSED, actual package1→2;stock8/currentqty5total15/parked delivery label total5/home product slot8 сохранены. Signing/publish/production-upgrade skipped на develop. Предыдущие40178918977 и40182783528 выявили исправленные UI/fixture ошибки;40183539310 прошёл47instrumentation, но остановился на сборе артефактов после UTP uninstall. Final driver явно удерживает instrumentation lifetime для2scale cases/capture и делает clean install перед4seed, gates не ослаблялись.

02f W01/W03/W07/DS04 в указанном scope ci-verified. RoomSQLschema5/payloads/signing/main/stable прежние, релиз не публикуется. Physical/OEM/memory pressure/font200%/paired Web walkthrough остаются позже по решению владельца; full02/device не объявлены закрытыми. Следующий шаг — аудит оставшихся acceptance01/02 и подготовка03a (минимальная смена и денежные примеры) перед финансовым кодом.03 автоматически не реализовывался.

## 2026-10-27 — визуальная рабочая зона

По запросу пользователя переносим pinned layout/размеры рабочей зоны до следующего этапа. Контракт docs/WORKSPACE-VISUAL.md: cart380/source grid/toolbars; будущие клиент/печать/загрузка/строчный комментарий открывают Soon. Qty/remove через строку; поиск раскрывается иконкой. Physical stock отдельно от reservations/sale availability, точная дробь для порций. Room/identity/финансовые команды неизменны. Pixel-perfect/device/dark pending.

Visual checkpoint завершён на develop:3e11c33/run40461096340 success.80JVM/90API36 instrumentation, actual updater сохранил current quantity5/total15/home slot8/parked/shift/split/refund/sale; runtime Room8 и signing unchanged. Screenshots reviewed: cart top alignment, source typography/padding/type-chip,150% portrait bottom/landscape side by side. Physical/dark/paired pixel diff pending. Не начинать inventory04 в этой задаче;03c audit/release checkpoint остаётся следующим плановым.


2026-11-10 W04/W06/W08/W10: редактор папок, appearance и responsive folder grid по текущему Web + запрошенные цвет/символ/columns/height. Codec layout1/2, CAS/replay/rollback; stock не меняется. ../../docs/FOLDERS-HISTORY-UI.md. Device pending.


2026-11-10: по уточнению владельца убран внутренний pencil из folder modal. В editing отдельная кнопка Открыть в top-right folder tile сохраняет editingState; тело плитки открывает настройки. docs/FOLDERS-HISTORY-UI.md обновлён. Только UI, формат/права/данные прежние.

2026-11-16 A07/WC01–WC06 implemented locally: [dependency matrix и bounded observation cache](../../docs/A07-WORKSPACE-OBSERVATION.md). Каталог переиспользуется для cart/balances/layout, recipe/modifier tables включены явно; metadata payload equality/cancellation/dataset scope. Финансовые команды используют свежий snapshot(), schema10/backup прежние. Evidence — harness/build-log.md; без UI/remote CI acceptance.

18.11.2026 RYU02: CartRevalidator разрешает только проверенный Composite recipe-batch mass→PIECE/yield1 с прежним full-yield root request. Rebuild requests/graph, preserve quantity/IDs/extras/price. Авто refresh current/parked внутри catalog transaction; nested recipe/weighted/simple/partial guards не выключены. Контракт ../../docs/PRODUCT-STOCK-WEB.md; evidence — build-log. Без push.

19.11.2026 CP01–CP05: новый пункт «Разделить чек», отдельное широкое preview-окно (не split payment). Владелец подтвердил: слева текущий, справа в отложенные с редактируемым названием; клиент/доставка только слева, правый «На месте». Сохраняются snapshots цен/скидок/рецептур/модификаторов. Commit current/parked/registry/result/audit атомарен и идемпотентен, без движения денег/остатков. Прежний HALF_UP может дать разницу1коп.; preview раскрывает её. Частичная оплата/активные online/выбранные подарки защищены. Контракт docs/CART-PARTITION.md, тесты и ограничения — build-log.


2026-12-23 W02/W04: удаление позиции свайпом требует подтверждения. Отмена сохраняет заказ, результат удаления отображается существующим временным баннером после локальной записи. Отложенные чеки можно закреплять звёздочкой; последовательность закрепления хранится в parked payload, старые записи считаются незакреплёнными. Последний закреплённый чек первый, открепление возвращает обычную сортировку. Закрепление относится к записи отложенного чека и исчезает при её открытии либо удалении.

2026-12-29 W04. Закрепление сохраняется за заказом при открытии, редактировании, повторном откладывании и переключении между заказами. Исходная последовательность закрепления сохраняется. Снять звёздочку можно вручную. Для отложенных заказов сохранён прежний формат записи.
