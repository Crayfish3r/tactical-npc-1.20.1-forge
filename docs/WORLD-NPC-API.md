# Tactical NPC для открытого мира Utopia

Серверный API входит в основной мод Tactical NPC AI. Целевая среда — Minecraft 1.20.1, Forge 47.4.20, Java 17 и TaCZ **1.2.0-hotfix**. [Проверки после миграции TaCZ](TACZ-1.2.0-MIGRATION.md)

Рабочий checkout — `Crayfish3r/tactical-npc-1.20.1-forge`, ветка `feature` на `9184388`. Поиск ветки `tactical-tablet` в этом репозитории вернул пустой результат. Исходные незакоммиченные правки сохранены.

## Спавн

`TacticalNpcWorldApi.spawn(WorldNpcSpawnRequest)` вызывается на серверном потоке. Запрос содержит уровень, позицию ног, yaw/pitch, `SpawnMemberSpec` с оружием, боезапасом, сложностью и приказом с радиусом, имя scoreboard-команды и UUID встречи. `fireMode` и `texture` допускают `null`.

Сервис пробует исходную точку и при необходимости ищет безопасную опору поблизости в загруженных чанках. `canSpawnAt` получает выбранную фактическую позицию ног до добавления сущности. Отказ предиката завершает вызов с `POSITION_DENIED`. Остальные причины отказа имеют коды `INVALID_REQUEST`, `INVALID_WEAPON`, `NO_SPACE` и `ENTITY_REJECTED`. У успешного результата есть ровно один UUID.

Оружие создаётся с пустым магазином и патронником. `FINITE` передаёт запас в штатный TaCZ dummy ammo и использует native reload. Явный режим сверяется с данными оружия и действующими ограничениями поддержки. При `null` используется прежний приоритет AUTO → SEMI → BURST. Приказы сохраняют игровую семантику Tactical NPC, включая переход режима стоянки из STAND в DEFEND.

```java
// Импорты из dev.zuma.tacticalnpc.api, dev.zuma.tacticalnpc.core,
// dev.zuma.tacticalnpc.entity и com.tacz.guns.api.item.gun.FireMode.
var spec = new SpawnMemberSpec(
    new ResourceLocation("tacz:glock_17"), TacticalNpcEntity.AmmoPolicy.FINITE,
    32, OrderState.Kind.DEFEND_AREA, 24, NpcDifficulty.DEFAULT);

var result = TacticalNpcWorldApi.spawn(new WorldNpcSpawnRequest(
    level, origin, yaw, pitch, spec, FireMode.SEMI, "utopia_bandits",
    new ResourceLocation("utopia:textures/entity/npc/street_bandit.png"), encounterId,
    actualFeet -> encounterAllowsSpawn(level, actualFeet),
    player -> encounterAdmits(player) && !isInSafeZone(player),
    false,  // выдача и броски гранат SBW отключены
    true)); // Utopia генерирует экипировку в собственной логике дропа

if (result.success()) {
    rememberNpc(encounterId, result.npcId());
} else {
    LOGGER.debug("Bandit spawn declined ({}): {}", result.status(), result.diagnostic());
}
```

Для Uzi используйте `tacz:uzi` + `AUTO`, для AA-12 — `tacz:aa12` + `SEMI`. Имя scoreboard-команды общее для всей группы бандитов, даже если они созданы отдельными вызовами и у встреч разные UUID. Tactical NPC удаляет членство конкретного временного NPC, сохраняя общую команду.

## Допуск, очистка и дроп

- `canAttackPlayer` вызывается на серверном потоке при выборе или проверке цели, перед штатным выстрелом и при попадании. Предикат должен читать актуальное состояние Utopia без I/O, загрузки чанков и побочных эффектов. Исключения означают отказ. Creative, Spectator и вышедшие из мира игроки исключаются штатно. При потере владельца пуля встречи теряет право причинять урон.
- Храните возвращённые UUID для подсчёта и очистки. `TacticalNpcWorldApi.remove(level, encounterId, npcId)` проверяет принадлежность, выполняет `discard()` без смерти и дропа и возвращает `false`, если сущность уже недоступна. API не загрузит чанк для удаления. Временная встреча заканчивается для NPC при потере серверного отслеживания. Сохранённая копия отклоняется до добавления в мир при чтении чанка или рестарте.
- На `LivingDeathEvent` проверьте `TacticalNpcWorldApi.isOwnedBy(event.getEntity(), encounterId)` и вызовите `equippedWeapon(event.getEntity(), encounterId)`. Результат содержит копию фактического `ItemStack` из основной руки и `ResourceLocation ammoId` из данных TaCZ. При `suppressEquipmentDrops=true` ванильный сброс экипировки пропускается. Utopia может подготовить использованный экземпляр оружия к дропу, ограничить патроны одним стаком и выполнить отдельный бросок с вероятностью 20% для балаклавы. Очистка через `remove` пропускает обработку смерти.

## Скин

Клиент ищет указанный ID в активных ресурсах, включая сторонние моды и ресурс-паки. Utopia поставляет оригинал в `assets/utopia/textures/entity/npc/street_bandit.png`. Поздний клиент получает override с начальным пакетом метаданных сущности. Для сохраняемых NPC `TacticalNpcEntity.setTextureOverride` записывает ID в NBT. При пустом поле или отсутствующем ресурсе используются скины scoreboard-команды.

## Исторические проверки с TaCZ 1.1.8-hotfix2

Проверены подписи `GunItemBuilder.setFireMode(FireMode)`, `GunData.getFireModeSet()`, `GunData.getAmmoId()` и `EntityHurtByGunEvent.Pre` командой `javap` по закреплённому JAR TaCZ. SHA‑256 TaCZ — `2CBB89F44333D2EB4E825D86D789FF119B272FF75184390B55BAFD4F0E7F10C2`.

### GameTests

Команды Python для этих проверок запускались через `uv run --no-project --offline python`.

- `tools/testing/run-gametests.py STAGE --tests 'WorldNpcApiTests,MatchNpcApiTests,IndependentNpcTests#finiteReloadConsumesReserve' --offline` выполнила 23 сценария, из которых прошли 22. Все 17 сценариев Арены и ручная конечная перезарядка прошли. Сценарий летящей пули остановился до выстрела из-за постороннего игрока в коридоре огня. Предшествующая попытка в песочнице остановилась при открытии lock-файла Gradle и выполнила 0 сценариев. [Игровой прогон](../forge-addon/build/test-runs/20261203T211417.078770Z-STAGE.log)
- После исправления расстановки `tools/testing/run-gametests.py FAST --tests 'WorldNpcApiTests' --offline` прошла 5 из 5. В том числе проверены отмена попадания уже выпущенной пули после закрытия допуска и запрет урона при потере владельца. Итоговое покрытие STAGE собрано из выборочных прогонов. [Результат FAST](../forge-addon/build/test-runs/20261203T211825.499462Z-FAST.json)
- `tools/testing/run-gametests.py FAST --tests 'WorldNpcApiTests#equipsPinnedPresetsAndReloadsFiniteReserve' --offline` прошла 1 из 1 при `ORG_GRADLE_PROJECT_sbwGameTests=true` и `ORG_GRADLE_PROJECT_sbwTestVersion=0.8.9-final`. Glock 17 SEMI, Uzi AUTO и AA-12 SEMI штатно перезарядились из конечного резерва и выпустили нативные снаряды. AA-12 в BURST отклонён. Бэкенд RGO успешно инициализировался, а все три пресета остались без гранат. [Результат проверки с SBW](../forge-addon/build/test-runs/20261203T213201.390107Z-FAST.json)

### Dedicated и графический клиент

- `tools/testing/run-world-npc-check.py --skin '<исходный char (3).png>'` подтвердила штатную выгрузку удалённого чанка, отсутствие временного NPC после возврата чанка и отсутствие сохранённого временного NPC после рестарта. Контрольный сохраняемый NPC вернулся с override текстуры. Оба сервера завершились штатным сохранением. Принудительный билет использовала только тестовая оснастка, чтобы воспроизвести загрузку удалённого чанка. [Лог выгрузки и загрузки](../forge-addon/run/world-npc-check/20261203T212424Z/server-1.log) · [Лог рестарта](../forge-addon/run/world-npc-check/20261203T212424Z/server-2.log)
- Проверка сетевого клиента остановилась на status ping в первом запуске и в ходе Forge-handshake во втором. Для визуальной проверки `tools/testing/run-world-npc-check.py --skin '<исходный char (3).png>' --visual-from 'forge-addon/run/world-npc-check/20261203T212424Z'` загрузила копию сохранённого тестового мира со встроенным сервером. NPC существовал до подключения клиента. Рендерер получил ID через метаданные, показал оригинальный PNG 64×64 с SHA‑256 `A9E91B85F75490BF65CCB965CF609036CACC461DCDF771F8E8E394D7E4068FD2` и выбрал синий командный скин для отсутствующей текстуры. Повтор с неподвижным NPC также прошёл. [Протокол dedicated и сетевого клиента](../forge-addon/run/world-npc-check/20261203T212424Z/receipt.json) · [Визуальная проверка](../forge-addon/run/world-npc-check/20261203T213432Z/receipt.json) · [Снимок](../forge-addon/run/world-npc-check/20261203T213432Z/client/screenshots/world-npc-skin.png)

### Production JAR

- Из `forge-addon` запущена `./gradlew.bat clean build --offline --console=plain`. На первом игровом кэше ForgeGradle под Windows удержал открытым свой промежуточный SRG JAR во время `clean`. Повтор той же команды с локальным `--init-script ./run/world-npc-check/keep-fg-cache.init.gradle` очистил результаты компиляции, сохранил кэш зависимостей и завершил сборку и реобфускацию. Выполнены 14 задач. [Сбой clean](../forge-addon/run/world-npc-check/production-clean-build-locked-cache.log) · [Итог сборки](../forge-addon/run/world-npc-check/production-clean-build.log)
- `uv run --no-project --offline python -B tools/verify-production-artifacts.py` прошла. В основном JAR проверены публичные классы API, Java 17 и граница зависимостей. Проверка архива через `jar tf` подтвердила отсутствие тестовых классов и ресурсов Utopia. Размер основного JAR 403 156 байт, SHA‑256 `5C5139835DE9C92281CEBB61C2D6696B52A650CD5DDA1F5A3C0D3357795F27C4`. [Основной JAR](../forge-addon/build/libs/tacticalnpcai-0.2.0.jar) · [Результат проверки архивов](../forge-addon/run/world-npc-check/production-artifacts.json)

### Git diff

`git diff --check` завершилась с кодом 0. Новые файлы дополнительно проверены на завершающие пробелы.

### Границы проверки

Визуальная проверка прошла на встроенном сервере, а сетевой вход на dedicated остался непроверенным. Dedicated и GameTests запускались через ForgeGradle в пользовательской среде разработки. Отдельный игровой запуск упакованного production JAR, интеграция с модом Utopia и TaCZ 1.2.0-hotfix требуют собственных проверок.

## Изменённые файлы

| Область | Файлы |
|---|---|
| Публичный API и безопасное размещение | `TacticalNpcWorldApi.java`, `WorldNpcSpawnRequest.java`, `WorldNpcSpawnResult.java`, `NpcSpawnService.java` |
| Политика допуска, жизненный цикл, экипировка и скин | `TacticalNpcEntity.java`, `CombatTargets.java`, `ShotSafetyEvents.java`, `GunSupport.java`, `SbwGrenades.java`, `NpcClient.java` |
| Проверки | `WorldNpcApiTests.java`, `WorldNpcDedicatedSmoke.java`, `WorldNpcClientSmoke.java`, `ClientSmokeFixture.java`, `tools/testing/run-world-npc-check.py`, тестовый параметр `forge-addon/build.gradle` |
| Интеграция | `docs/WORLD-NPC-API.md` |
