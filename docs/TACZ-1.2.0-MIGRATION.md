# Миграция на TaCZ 1.2.0-hotfix

Рабочая ветка `feature`, исходный коммит `2962d2f`. Minecraft 1.20.1, Forge 47.4.20, Java 17 и версия Tactical NPC AI 0.2.0 сохранены.

## Артефакты и сравнение API

| Официальный артефакт | SHA-256 |
|---|---|
| `tacz-forge-1.20.1-1.2.0-hotfix.jar` | `6B26506E73CFBC8AD56C39D4DA09B9463DFA7E23B8B13389B80354E526548F5D` |
| `tacz-forge-1.20.1-1.2.0-hotfix-sources.jar` | `AF4341378D073DA4837E822605A93F14890E4CFFFD8597C69E7CFFAD556C0EC0` |

Бинарник и исходники загружены из официального релиза Modrinth `4yAbMXbz`. Имя Forge-файла также сверено с CurseForge `9623132`. Вложенные `luaj-core` и `luaj-jse` остались байт-в-байт версии `3.0.8-figura` в `META-INF/jarjar/`. Новый Simple Bedrock Model 2.6.3 поставляется внутри TaCZ. Gradle загружает единственную TaCZ-зависимость из `libs/` по координатам `local:tacz-forge:1.20.1-1.2.0-hotfix`. [Релиз и исходный JAR](https://modrinth.com/mod/timeless-and-classics-zero/version/1.2.0-hotfix) · [Файл CurseForge](https://www.curseforge.com/minecraft/mc-mods/timeless-and-classics-zero/files/9623132)

Сигнатуры сравнивались через `javap` на двух бинарниках. Семантика проверялась по официальному исходному JAR 1.2.0-hotfix. В стандартном gun pack сохранены все 54 ID предыдущей версии, включая `tacz:ak47`, `glock_17`, `uzi`, `aa12`, `b93r`, `ai_awp` и `rpg7`. Всего в новом пакете 70 ID. Миграция идентификаторов оружия не понадобилась.

| Изменение в TaCZ | Интеграция Tactical NPC |
|---|---|
| `GunTime`, `ShooterDataHolder.currentGunId/gunScriptFailed` и `GunScriptGuard`. NPCs 2.1.0 в двухаргументном `AutoGunOperator.shoot` передаёт wall-clock время. Нативная проверка TaCZ возвращает `NETWORK_FAIL`. | `TaczGunController.observe` сверяет текущее нативное оружие и состояние скрипта. `apply` передаёт `GunTime.nowMillis() - baseTimestamp` через нативную трёхаргументную перегрузку `IGunOperator.shoot`. Она сохраняет штатные проверки времени, cooldown, затвора, магазина и выстрела. |
| `xmag_reload_logic` при пустой перезарядке пропускает досылание для открытого затвора. Путь ресурса и набор экспортируемых хуков сохранились. | `GunSupport.verifyResources` сверяет SHA-256 `A064DE5966E9855C0967319F3EFC6894A402E0A2D419BBFA8AC7562EED5B489C` по активному ресурсу. `rejection` также требует успешно загруженную Lua-таблицу и прежний allowlist. Генерация ресурсов продолжает инвалидировать кэш и готовность оружия. |
| TaCZ добавил `GunFirePostEvent`, `GunFinishReloadEvent`, выгрузку патронов, виртуальные attachments и опции выхода из ADS. `getBuiltInAttachments` теперь возвращает значения `BuiltInAttachment`. | Используемые сигнатуры `IGun`, `TimelessAPI`, `GunItemBuilder`, `CommonGunIndex` и свойства `GunProperties` сохранились. Готовность, перезарядка, болт, ADS и обработка патрона по-прежнему принадлежат TaCZ. Tactical NPC не использует новое API выгрузки и виртуальные attachments напрямую. |
| Нативный `GunFireEvent` по-прежнему отменяем и предшествует циклу создания пуль одного патрона. `EntityHurtByGunEvent.Pre` остаётся до прямого урона. У RPG нативный список взрыва всё ещё проходит через Forge `ExplosionEvent.Detonate`. | `ShotSafetyEvents` сохраняет исходные точки контроля. Для подсчёта и слышимости используются состоявшиеся добавления нативных пуль. Новое событие после выстрела и пакеты TaCZ обрабатываются самим TaCZ. Предикторы продолжают читать скорость из актуального кэша, а гравитацию, трение и срок жизни из метаданных патрона. |
| Пакет по умолчанию экспортируется TaCZ по версионному отпечатку. При изменении TaCZ сохраняет резервную копию экспортированной папки и обновляет её. `CommonAssetsManager` и `ScriptManager` участвуют в перезагрузке ресурсов. | Tactical NPC проверяет загруженный сервером ресурс на старте и при `OnDatapackSyncEvent` полной перезагрузки. Старый или подменённый Lua отклоняется. |
| TaCZ сохраняет хуки `HumanoidModel` и `ItemInHandLayer` для `LivingEntity` и передаёт наблюдателям нативные действия оружия. | Модель, текстуры и renderer Tactical NPC сохранены. Новые проверки клиента входят только в набор `-PclientSmoke`. |

Публичные пакеты, mod ID `tacticalnpcai`, entity ID `tacticalnpcai:npc`, команды, сохранения и контракты Match API и World API сохранены. Схемы NBT, ammo policy, балансовые настройки и `ai-core` не менялись.

## GameTests и optional NPCs 2.1.0

- `uv run --no-project --offline python tools/testing/run-gametests.py STAGE --tests <selection> --offline`, standalone — **22/22**. Проверены нативные пули и ракеты, конечный и бесконечный резерв, затвор, замена оружия, кэш метаданных, стекло и непрозрачная преграда, смена команды в очереди, подавление, слух, Match API и World API. Полная команда с selection в результате прогона. [Standalone STAGE](../forge-addon/build/test-runs/20261204T154431.960474Z-STAGE.json)
- Combined STAGE с `--legacy` до исправления часов — **7/12**. Пять сценариев с выстрелами NPCs останавливались на штатной проверке сети. Сценарий Tec-9 прошёл. Из семи патронов конечного резерва все семь остались в магазине при пустом патроннике. Проверка без доверенного ресурса отклонила скрипт, а восстановление ресурса снова его разрешило. [Первый combined STAGE](../forge-addon/build/test-runs/20261204T154951.421753Z-STAGE-compat.json)
- Повтор пяти упавших сценариев вместе с независимыми бандитами и сменой команды во время очереди — **7/7**. В режиме Tactical AI адаптер NPCs прошёл нативные SEMI/AUTO/BURST, границы видимости, защиту союзников, получение и освобождение управления. Оригинальный путь стрельбы NPCs вне управления Tactical AI по-прежнему использует старую временную шкалу. [Повторный combined STAGE](../forge-addon/build/test-runs/20261204T155340.625614Z-STAGE-compat.json)
- `FAST --tests 'SbwDroneTests#scatteredTaCzFireAtHostileDroneWithinFiveChunks' --offline` с `ORG_GRADLE_PROJECT_sbwGameTests=true` и `ORG_GRADLE_PROJECT_sbwTestVersion=0.8.9-final` прошёл **1/1**. Нативные пули действительно повредили враждебный дрон. Стена, дальность и смена команды пилота сохранили свои ограничения. [Результат SBW](../forge-addon/build/test-runs/20261204T160203.511029Z-FAST.json)

Итоговое покрытие STAGE собрано из выборочных запусков. Исправление часов меняет точку вызова только для запросов выстрела. Для независимого NPC оно совпадает с формулой его штатной двухаргументной перегрузки. Успешные проверки Lua, перезарядки, затвора, NBT и остальных входов переиспользованы. Релизная и нагрузочная матрицы в этот объём не входили.

## Dedicated и старое сохранение

Два запуска `gradlew.bat --offline --console=plain runServer -PdedicatedDir=<копия>` прошли. Использована копия мира `command-normal-20261028T090943`, сохранённого с TaCZ 1.1.8-hotfix2. TaCZ обновил экспортированный gun pack. `/reload` подтвердил новый SHA-256 Lua. Сразу после обновления и после штатного сохранения и рестарта содержимое NBT и основной руки совпало с эталоном. Совпали UUID, имя Steve, команда, DEFEND 128, точка приказа, DEFAULT, Glock 17 SEMI, магазин 16, патронник и оставшийся конечный резерв 20. Forge сообщал о смене версий модов и перенумерации некоторых предметов TaCZ. Проверенный экземпляр оружия восстановился по прежнему ID. [Протокол и команды](../forge-addon/run/tacz120-audit/dedicated-155704/receipt.json) · [Загрузка старого мира](../forge-addon/run/tacz120-audit/dedicated-155704/upgrade.log) · [Рестарт](../forge-addon/run/tacz120-audit/dedicated-155704/restart.log)

## Графический клиент

`gradlew.bat --offline --console=plain runClient -PclientSmoke -PclientSmokeWorld=tacz-weapon -PclientDir=<копия>` прошла со встроенным сервером. Зафиксированы 297 кадров с AK-47 у NPC, синхронизация ADS и смена позы руки, начало и завершение штатной перезарядки, заполненный магазин, один `GunFirePostEvent` и запрос воспроизведения `tacz:ak47/ak47_shoot_3p`. [Команда и результат](../forge-addon/run/tacz120-audit/client-155950/receipt.json) · [Снимок ADS](../forge-addon/run/tacz120-audit/client-155950/client/screenshots/tacz-native-weapon-smoke.png)

## Сборка, API и зависимости

`fetch-dependencies.ps1` подтвердила SHA-256 TaCZ и NPCs. `gradlew.bat compileJava -Pprofile --offline --console=plain` прошла. Компиляция профиля проверяла обращения к TaCZ без запуска игрового профиля. [Лог компиляции](../forge-addon/run/tacz120-audit/profile-compile.log)

Первая production-сборка закончилась успешно, но проверка архива обнаружила классы от предшествующего client smoke. Список диагностических флагов добавлен во входы `compileJava` и `processResources`. После успешного `compileJava -PclientSmoke` повтор `gradlew.bat build dependencies --configuration runtimeClasspath --offline --console=plain` заново скомпилировал основной набор и выполнил `reobfJar` и `reobfCompatJar`. `uv run --no-project --offline python -B tools/verify-production-artifacts.py` прошла. В основном runtime classpath обнаружена только одна TaCZ-зависимость, `1.2.0-hotfix`. Сравнение с прежним production JAR подтвердило побайтовое совпадение всех 19 class-файлов пакета API, включая Match API и World API. [Исходный отказ верификатора](../forge-addon/run/tacz120-audit/production-verifier-rejected.log) · [Успешная сборка](../forge-addon/run/tacz120-audit/production-build.log) · [Проверка JAR](../forge-addon/run/tacz120-audit/production-artifacts.json) · [API и runtime classpath](../forge-addon/run/tacz120-audit/binary-api-and-classpath.json)

Основной JAR, 403 428 байт, SHA-256 `6E6C301552FD117E13CE437510ED3C196F5FFECCC9096AB928D29A10C89E589C`. [tacticalnpcai-0.2.0.jar](../forge-addon/build/libs/tacticalnpcai-0.2.0.jar)

Дополнительный JAR для NPCs 2.1.0, SHA-256 `B2FDA7FEDAB8EF30EC02CA443C1F5B56764B6EFA4F8C5DE7AF174008F8A3DF33`. [tacticalnpcai-0.2.0-npcs-compat.jar](../forge-addon/build/libs/tacticalnpcai-0.2.0-npcs-compat.jar)

## Границы проверки

Клиентский smoke использовал локальный Forge-канал встроенного сервера. Сетевой клиент на dedicated, клиентский renderer NPCs 2.1.0, установка упакованных JAR в отдельный игровой инстанс, полный TacticalTablet и сторонние gun packs остались вне прогонов. Новые визуальные эффекты TaCZ по отдельности не оценивались. `git diff --check` прошла.

## Изменённые файлы

| Область | Файлы |
|---|---|
| Зависимости и упаковка | `forge-addon/build.gradle`, `forge-addon/fetch-dependencies.ps1`, основной и дополнительный `META-INF/mods.toml`, `TacticalNpcAiMod.java`, `tools/testing/fixtures/match-api-consumer/build.gradle`, `tools/verify-production-artifacts.py` |
| Оружейная совместимость | `GunSupport.java`, `TaczGunController.java` |
| Регрессии | `IndependentNpcTests.java`, `ClientSmokeFixture.java`, `NativeWeaponSmokeFixture.java`, `NativeWeaponSmokeProbe.java` |
| Документация | `AGENTS.md`, `README.md`, `forge-addon/README.md`, `MVP-TESTING.md`, `docs/COMMANDS.md`, `docs/TEST_PLAN.md`, `docs/INTEGRATION-AUDIT.md`, `docs/MATCH-NPC-API.md`, `docs/WORLD-NPC-API.md`, `docs/SBW-GRENADE-THROWING.md`, `docs/DEVELOPMENT-PLAN.md`, этот отчёт |
