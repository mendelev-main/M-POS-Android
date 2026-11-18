# Карточка клиента и настройки принтера

18.11.2026. Локальная доработка интерфейса по запросу владельца, без remote/publish. Стиль — текущие кассовая смена и инвентаризация: карточки radius20/outline1/padding18, actions radius14/height44, detail rows radius13, общие MposDialog/MposCloseButton/MposPosControl, typography/theme приложения. Источник поведения — существующие native handlers и закреплённые ONLINE-LOYALTY-PARITY/PRINTING-08; новая компоновка явно заменяет прежние размеры/отступы, backend contract не меняется.

## CPW01 — клиент текущего заказа

- Диалог до720dp, padding24/gap18; шапка с именем, телефоном, инициалом и общим крестиком. Telegram отдельной компактной строкой, доступен по прежнему username guard.
- Контакты и программы в outlined cards. `CustomerProgramOverview` общий для checkout/admin: orange accumulation/green ready, спокойный8dp progress и точное число доступных подарков из profile. Используется прежний tested `loyaltyProgramProgress` с guard required<=0; не новый расчёт entitlement.
- Убрать/сменить/готово равной высоты, на широком окне одна строка, при недостатке ширины два ряда. Use/revoke gift, enroll, refresh и error gating/проверка selected подарков прежние.

## CPW02 — клиент администратора

Полноэкранная карточка сохранена. Контент центрирован до1240dp, gap18, контакты слева260–300dp и программы/история справа при достаточной ширине, на узком окне вертикально. Убраны двойные большие внутренние отступы. Контакты/акции/операции обведены единым контуром. Начисления/покупки — равные переключатели; корректировка:44dp +/- controls и равные save/cancel, обновление данных после ошибки отдельной строкой. Server profile/ledger/orders, enrollment, generation/credentials, idempotency requestId/sentPayload и обработка403/unknown результатов не менялись. Пароль по-прежнему маскирован. Telegram вызывается только явным действием пользователя.

## PCW01 — принтер

Диалог до980dp, footer виден независимо от прокрутки тела. Поля name/IP рядом, бумага58/80 кнопками и copies ниже; переключатель enabled в подключении. Порт прежний TCP9100, не добавлена фиктивная редактируемость отсутствующего в конфигурации поля.

Далее два раздела рядом (на узком окне друг под другом):
- Платёжные чеки: printReceipts/autoReceipt/paymentComments/receiptTitle/registerLabel/phrases/drawer.
- Кухонные заказы: printOrders/autoKitchen/categories. Существующие категории из form сохраняются даже если их уже нет в локальном справочнике. Выбор по всей строке/checkbox, подсписок ограничен220dp по высоте. Обновление category set читает актуальную форму на момент нажатия, без захвата устаревшей копии.

Редкие параметры в раскрываемом блоке: printMode/printWidth/dpi/initCommand/cutCommand/drawerCommand. Сворачивание не меняет form. Все исходные PrinterConfiguration поля/revision и callbacks onSave/onDelete/onTest сохранены; нормализация через validated/PrinterSettingsStore прежняя.

## PCW02 — действия принтера

Вид чека/проверка связи/пробная печать сгруппированы; status отдельно от настроек, footer delete/cancel/save одной высоты. Удаление подтверждается компактным окном; крестик/отмена возвращают в редактор, сохраняя несохранённую локальную форму. Busy guards и printPending для тестовой печати retained. Preview renderer/ESC-POS/макет бумажных чеков не меняются; лишняя дублирующая кнопка «Закрыть» в preview убрана, остаётся общий крестик. Диагностика/печать не запускаются автоматически при открытии.

## Проверки и приёмка

CPW01/02,PCW01/02 implemented locally.20existing JVM regressions passed +assembleDebug: конфигурация/валидация/receipt fields, печатные данные, loyalty price, customer search/QR/progress. Команды — harness/build-log.md. UI/Compose screenshot tests не добавляются по решению владельца; manual acceptance pending.

В Android Studio проверить light/dark, длинное имя/название акции, доступный подарок и корректировку, вкладки истории; принтер58/80, сохранение полей после сворачивания advanced и отмены удаления, сохранение categories и возврат из preview. Реальный backend и бумажный образец проверяет владелец отдельно. Агент не выполнял внешние запросы/реальную печать/публикацию.
