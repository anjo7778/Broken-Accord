# Optional targeting API v1

NeoForge 21.1.x mod ID `brokenaccord_performance`. Public static methods on
`dev.brokenaccord.performance.TargetingApi`. Resolve once by reflection if present.
No required compile or runtime dependency for main.

```java
boolean submit(ServerLevel level, UUID match, List<? extends LivingEntity> soldiers,
               int[] teams, double range)
int drain(ServerLevel level, UUID match, BiPredicate<LivingEntity, LivingEntity> stillEnemies,
          BiConsumer<LivingEntity, LivingEntity> apply)
void cancel(ServerLevel level, UUID match)
```

All calls on the **server thread**. Use a fresh UUID per battle and dimension.
Each AI update, drain before submitting. Each list element is both seeker and potential target.
Supply parallel integer team IDs (e.g. 0 NATO and 1 EDC). Different IDs are enemies.
Pass 2–2048 distinct loaded living soldiers in one level and range in (0, 256] blocks.
The mod takes the snapshot during submit. It keeps no entities, collections or callbacks.
One job pending per match. A false return means no new job accepted.

Drain returns the number applied, or zero if unavailable. It re-resolves both live entities,
checks age, identity, life, level and range before each callback. Main must check membership,
current hostility, orders, visibility and any game-specific rules in stillEnemies.
Only set the target in apply. Use vanilla targeting for missing, pending or rejected results.
Call cancel on match end/reset, before reusing a key. Level unload and server stop also clear work.
