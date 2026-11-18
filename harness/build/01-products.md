# Этап 01 — Товары

2026-11-08: перенос Web-вкладки «Состав и остатки» — [контракт и проверки](../../docs/PRODUCT-STOCK-WEB.md). Простой: единицы, read-only сохранённая себестоимость, остатки/флаги, упаковка с единицей содержимого. Составной: выход, строки с количеством/единицей/стоимостью, встроенный поиск/категории, +ещё, авто/ручной выход и защита циклов. Новые UI-рецепты продаются целым рецептом; существующие модели и история сохраняются. Новые local metadata v2 включены в backup validation. Визуальная приёмка владельца pending.

Статус: инкремент01a ci-verified с CI evidence в [CATALOG-01A.md](../../docs/CATALOG-01A.md); 01b domain/Room schema2/editor ci-verified API28/35, run40094842882; 01c ci-verified API28/35, run40098187895; device pending

## Объём

Реализовать P01–P10 из docs/PRODUCTS-WORKSPACE.md; Room и migrations, доменные модели каталога.

## Зависимости и источники

Порядок/зависимости: `PLANS.md`. Источник: `docs/SOURCE.md`, карта: `docs/PARITY.md`; архитектура/данные: `docs/ARCHITECTURE.md`, `docs/DATA.md`. Перед реализацией уточнить сценарии по pinned исходнику, добавить тестовые fixtures и acceptance details для этой итерации.

## Детализация перед кодом

[Сценарии и инкременты](../../docs/CATALOG-WORKSPACE-SPEC.md), [контракты и fixtures](../../docs/IMPLEMENTATION-CONTRACTS.md). Взять первый незакрытый инкремент; полный диапазон acceptance не считать выполненным после одного шага.

## Системные gates

До 01a: [модель/типы](../../docs/DOMAIN-MODEL.md), явная денежная единица цены, decimal limits и первая Room schema. До 01b: precision при неконечном делении recipeYield. Миграции/фото fault cases — [RESILIENCE.md](../../docs/RESILIENCE.md); приёмка SYS-01/SYS-02.

## Модульная детализация

[Контракты инкремента](../../docs/FOUNDATION-CONTRACTS.md); [карта модулей](../../docs/MODULES.md), [порядок/документационные gates](../../docs/DOCUMENTATION-PLAN.md).

## Требования пользователя2026-10-24

Редактирование остатка в карточке без ввода причины; внутри atomic delta/revision, F11–F13. Дизайн/общие компоненты по [DESIGN-SYSTEM.md](../../docs/DESIGN-SYSTEM.md), DS01–DS07. Полный типовой scope Web не сокращается выбранной последовательностью01a/01b.

## Приёмка

Все P IDs с JVM/Room/UI evidence; фото и restart на устройстве.

Для каждого критерия записать implemented / ci-verified / device-verified и evidence. Проверить happy path, отказ хранения, повтор действия и restart там, где есть сохранение. Детальные UI и integration сценарии уточняются при начале этапа.

## Вне этапа

Продажи, реальный backend, импорт всех Web данных.

## Контекст и результат

Значимые решения в `harness/context/01-products.md` при начале работ; наблюдаемые результаты в `harness/build-log.md`.


Начало01b: [precision и доменный контракт](../../docs/CATALOG-01B.md). P04/P05/P07: domain/Room migration/editor implemented; точный CI результат — build-log. Полный этап01 не закрыт.


01c: [контракт modifier/photo](../../docs/CATALOG-01C.md), migrations2→3/1→3, command guards/staging fault tests/UI. РезультатыCI — build-log; физическая приёмка отдельно.


Текущая поддержка — [Android16+](../../docs/ANDROID-SUPPORT.md); предыдущие API28/35 evidence исторические. Порядок категорий и [финальный audit](../../docs/CATALOG-ACCEPTANCE.md) добавлены; coreCI36 ci-verified20instrumentation/run40099706934, full01/device ещё не закрыты.


P03 appearance: [цвет/обозначение/schema4](../../docs/CATEGORY-APPEARANCE.md) ci-verified API36/run40101394875/attempt2,26JVM/24instrumentation+2explicitUI/updateE2E; device отдельно.

2026-11-08: локальный инкремент P01–P10/T01–T10 — [CATALOG-WEB-PARITY](../../docs/CATALOG-WEB-PARITY.md): таблица/поиск/фильтр/категории, редактируемые metadata, usage, picker, сохранение/отмена. Admin/ledger/revision/история сохранены; device/pixel pending.

10.11.2026 PCE01–04 implemented locally/PCE05 local validation: [компактная карточка товара](../../docs/PRODUCT-CARD-POLISH.md). Модификаторы по текущему Web, requested compact variation; stock flags shared switches above fields. Device verification pending.

2026-11-10 P02/T02 category channels и visual parity: ../../docs/PRINT-CATEGORIES-TOPBAR-PARITY.md. Device pending.


2026-11-10: alwaysAvailableOnline switch, product details/draft/backup v4 — ../../docs/ONLINE-ALWAYS-AVAILABLE.md. UI/site verification pending.


2026-11-10: catalog success feedback вынесен в компактный overlay2500ms; persistent error banners сохранены. Адресные проверки TransientMessagesTest + main compile, результат в build-log.

18.11.2026 RYU01/02 implemented locally: [выход состава г/кг →1шт.](../../docs/PRODUCT-STOCK-WEB.md), редактор+safe batch cart refresh.16JVM/4API36/assemble evidence — build-log; stock/history не изменяются, UI manual pending. Без push.

18.11.2026 CM01 implemented locally: [подсветка низкой наценки составных товаров](../../docs/CATALOG-WEB-PARITY.md), только список каталога; price<cost×1,70. Evidence — build-log; UI принимает владелец.
