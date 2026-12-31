# Broken Accord Trauma

Optional, client-side blood particles for private single-player Breakthrough. This source candidate needs the matching Main build with both BattleEffects queries. Leave the jar out to play the ordinary profile. There is no physics provider, gun code, network payload, saved wound, extra damage or death handler here.

## Client settings

Edit `config/brokenaccord_trauma-client.toml` in the instance with the game closed. These are the defaults for an installation with the jar present.

```toml
enabled = true
intensity = 8
lifetime = 12
perTick = 24
perSecond = 96
maxActive = 96
```

| Setting | Range | Meaning |
| --- | --- | --- |
| enabled | true or false | Set false to disable all Trauma effects. Other mods and vanilla hurt tint are independent. |
| intensity | 1–16 | Droplets per accepted hit, subject to the remaining budget |
| lifetime | 2–30 | Maximum unpaused ticks from the hit, including delivery delay |
| perTick | 1–64 | Droplets admitted per server tick and spawned per client tick |
| perSecond | 1–320 | Droplets admitted over any consecutive 20 server ticks |
| maxActive | 1–256 | Total live droplets in the scene |

A confirmed positive server damage event needs an owned arrow or TaCZ bullet and opposing active participants. A 20-tick history merges the two synchronous TaCZ portions by projectile and victim. Penetrating hits on different actors count separately. Droplets start near the model center, offset toward the shooter. This is an estimate. A burst can be reduced or dropped under load. The local queue holds at most 64 bursts and the camera range is 48 blocks. Sprays shrink and expire without decals. Cleanup removes only Trauma particles.

## Integration

On GitHub-hosted Linux with Java 21, build the ordinary Main jar first on the same commit. From the checkout root run `bash main/gradlew -p trauma clean build`. Override the input jar with `-PmainJar=/absolute/path/to/main.jar` when necessary. The output is `trauma/build/libs/brokenaccord_trauma-0.1.0.jar`. Load it as a separate runtime mod only in the companion trial. Keep the normal Main controls intact. Use one physics provider at a time.

For the hosted observer, set `BA_TRAUMA_TRACE=true` on both runs. At the end of every captured render, drain `org.brokenaccord.trauma.TraumaTrace.drain()` by reflection in the smoke harness only. Each record has a monotonic nanosecond timestamp. Preserve the original frame sequence independently of telemetry.

- POST records supported owned damage including disabled and zero amounts. Compare against the fixture's independent projectile and damage observations. Canceled inputs can have no Post, so the fixture must establish actual contact and cancellation.
- HIT records EMIT, DUPLICATE or LIMIT and queue success. Correlate by match, server tick, projectile UUID and victim entity ID. Two portions may have just one positive amount.
- START records actual particle submissions and the current and peak live counts. SKIP indicates zero submissions. DRAW marks the first geometry submitted for a burst. Neither proves visibility.
- EXPIRE marks removal of the final tracked droplet of a burst. RETIRE gives the remaining count after a sweep. CLEAR invalidates the server queue. RELEASE records zero tracked particles on the client. An idle clear can occur after 32 quiet ticks.
- OVERFLOW invalidates the observation. Treat absent or obscured frames as inconclusive. Require matched disabled and enabled originals, both factions, replay, cleanup and independent gameplay accounting before acceptance.
