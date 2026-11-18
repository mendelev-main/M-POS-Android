# Этап 00 — Фундамент

Статус: ci-verified — checks, emulator и signed release; device acceptance pending. Evidence: harness/build-log.md, Actions run 40023385742.

## Объём

Harness, docs, Compose bootstrap, CI, постоянный ключ и проверка identity.

## Зависимости и источники

Порядок/зависимости: `PLANS.md`. Источник: `docs/SOURCE.md`, карта: `docs/PARITY.md`; архитектура/данные: `docs/ARCHITECTURE.md`, `docs/DATA.md`. Перед реализацией уточнить сценарии по pinned исходнику, добавить тестовые fixtures и acceptance details для этой итерации.

## Приёмка

Инфраструктурные проверки, сборка, emulator smoke и signed APK. Физическая установка отдельно.

Для каждого критерия записать implemented / ci-verified / device-verified и evidence. Проверить happy path, отказ хранения, повтор действия и restart там, где есть сохранение. Детальные UI и integration сценарии уточняются при начале этапа.

## Вне этапа

Бизнес-функции и миграция рабочих данных.

## Контекст и результат

Значимые решения в `harness/context/00-foundation.md` при начале работ; наблюдаемые результаты в `harness/build-log.md`.

## Дополнение NAV, 2026-10-27

По запросу владельца до следующего предметного этапа — shared верхняя панель pinned Web: NAV01–NAV03, docs/TOP-NAVIGATION.md. Это отдельный UI checkpoint; новые склад/аналитика/клиенты/события не входят в объём. Контекст — harness/context/00-foundation.md, evidence — build-log.

16.11.2026 A08 IX01–IX06 implemented locally: [schema10/indexes/backup9/10](../../docs/A08-INDEX-MIGRATION.md), columns/FK/facts прежние. 361API36/549JVM+lint/build passed; EXPLAIN/p95/storage evidence в контракте/build-log, не remote CI/device verification владельца.

18.11.2026 TA01–TA05 implemented locally: [контракт временного доступа](../../docs/TEMPORARY-ADMIN-ACCESS.md). Capabilities проверяются в use cases и Room, не только UI. Фактические проверки — build-log; реальный Telegram/внешний вид pending.
