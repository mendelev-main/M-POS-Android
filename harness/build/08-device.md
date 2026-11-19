# Этап 08 — Оборудование и настройки

Последняя геометрия2026-11-08: единая строка шапки, «Настройки» слева, справа иконка панели, refresh и тема высотой48dp. Панель имеет accessible name «Панель администратора»; активная сессия выделена primaryContainer/primary рамкой и selected semantics. Вход/панель/выход работают как описано ниже, без текстового баннера режима.

Последнее уточнение шапки2026-11-08: «Панель администратора» открывает пароль при закрытой сессии, после успешного входа сразу панель; при активной сессии сразу открывает панель. Завершение сессии — внутри панели, закрытие окна сессию не завершает. Обновления — иконка двух стрелок рядом с переключателем темы. Солнце и луна — векторные пути pinned Web pos.html (stroke1.8, viewport24), не Unicode. Статусные подписи и административный баннер верхнего меню не показываются. Проверки доступа и lifecycle сохраняются.

Уточнение2026-11-08: кнопка «Открыть кассовый ящик» видна в открытой смене без административного входа. Пока открывает окно о будущем подключении; команд оборудованию не отправляет.

Статус: planned

## Объём

LAN ESC/POS, ящик, PDF/XLSX, Telegram; preferences и диагностика.

## Зависимости и источники

Порядок/зависимости: `PLANS.md`. Источник: `docs/SOURCE.md`, карта: `docs/PARITY.md`; архитектура/данные: `docs/ARCHITECTURE.md`, `docs/DATA.md`. Перед реализацией уточнить сценарии по pinned исходнику, добавить тестовые fixtures и acceptance details для этой итерации.

## Спецификация

[Сценарии, отказы и открытые контракты](../../docs/OPERATIONS-SPEC.md); [команды и регрессионные examples](../../docs/IMPLEMENTATION-CONTRACTS.md). Статус planned; описание не является evidence реализации.

## Приёмка

D01: mock transports; D02: печать не удваивает продажу; D03: ящик по cash/role; D04: fake Telegram; D05: физические образцы печати/экспорта.

Для каждого критерия записать implemented / ci-verified / device-verified и evidence. Проверить happy path, отказ хранения, повтор действия и restart там, где есть сохранение. Детальные UI и integration сценарии уточняются при начале этапа.

## Вне этапа

Bluetooth/USB и production рассылка без задачи.

## Контекст и результат

Значимые решения в `harness/context/08-device.md` при начале работ; наблюдаемые результаты в `harness/build-log.md`.

## Локальный инкремент настроек 2026-11-07

По отдельному запросу владельца ST01–ST05 implemented: ручная тема, скидки, доставка и шаблоны чеков; контракт и ограничения — [SETTINGS-CATALOGS](../../docs/SETTINGS-CATALOGS.md). Не означает реализации оборудования D01–D05. Device/визуальная приёмка pending.


2026-11-09: D01–D03 printer subset implemented локально: ../../docs/PRINTING-08.md. D04 и D05 не закрыты; весь этап08 не считается завершённым. UI/физические образцы принимает владелец, remote push не выполнялся.


2026-11-09: D04 implemented локально в согласованном scope Telegram смен/отчётов, ../../docs/TELEGRAM-08.md. 10 JVM(fake/loopback) passed; Kotlin/instrumented compile passed. Device и реальная доставка pending. Владелец отдельно отложил backend/online/owner commands; URL/ключи — параметры будущего подключения организаций. D05/прочие08-интеграции не считаются закрытыми.


2026-11-09: D04 owner analytics extension implemented локально: ../../docs/OWNER-ANALYTICS-TELEGRAM.md. Сменная/месячная статистика, PNG по пользовательскому PDF; каждый last-day close имеет отдельный snapshot/job. 17 JVM/fake HTTP passed; native render/read-only integration tests compiled only. Весь08/D05 physical acceptance pending, push не выполнялся.

2026-11-10 D01/D02 print parity increment: ../../docs/PRINT-CATEGORIES-TOPBAR-PARITY.md; D05 physical pending.

14.11.2026 TG-TTN01–TG-TTN06 implemented locally: отправка принятой ТТН картинками в группу; [контракт](../../docs/TELEGRAM-TTN.md). Запрет проведения без открытой смены, immutable employee snapshot. Реальный Telegram/визуальная приёмка pending.

2026-11-16 A17.2/AB06–AB08 implemented locally: Telegram HTTP suspend/cancellation, сохранён unknown marker и запрет автоматического повтора при неопределённом результате. Форматы сообщений/изображений/PDF/настройки и journal keys прежние. [Контракт](../../docs/A17-CRITICAL-SECTIONS.md), fake checks — build-log; реальные отправки не выполняются.

18.11.2026 PCW01/02 implemented locally: [настройки принтера](../../docs/CUSTOMER-PRINTER-WINDOWS.md), группировка полей/advanced/actions без изменения хранимой конфигурации и печатного протокола. JVM/compile — build-log, физическая печать/manual UI pending. Без push.

19.11.2026 TG-TTN07 implemented locally: [ручная отправка принятой ТТН из истории](../../docs/TELEGRAM-TTN.md). Dependencies05 receiving +08 Telegram, общий canonical/manual journal и прежний renderer. Адресные tests/build evidence — build-log; UI/планшет manual pending.


19.11.2026 TG-TTN08 implemented locally: [подтверждение отправки ТТН в окне приёмки](../../docs/TELEGRAM-TTN.md), dependencies05/08. Финансовое проведение отделено от подтверждения Telegram; повторяется только неподтверждённая отправка, не склад. Адресные tests/build — build-log; UI/рабочий планшет pending.

19.11.2026 TG-TTN09/TG-TTN10: безопасные коды этапов и fix форматирования дробных raw quantity/packSize для Telegram ТТН; [контракт](../../docs/TELEGRAM-TTN.md). Regression воспроизводит CALC/VALUE до fix; финансовые документы не меняются, физический планшет manual pending.
