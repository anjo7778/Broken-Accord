"""Test branch only. Use the existing gameplay driver with one pinned add-on."""
import hashlib, os, re, subprocess, sys, tomllib, zipfile
from pathlib import Path
from urllib.parse import quote

if os.getenv("RUNNER_ENVIRONMENT") != "github-hosted" or os.getenv("GITHUB_REF") != "refs/heads/test/optional-mods":
    raise SystemExit("Hosted test branch only")
profiles = {
    "control": [],
    "movement": [(8661706,"[TACZ] Movement-mc1.21.1-1.0.3.jar"),(7389814,"player-animation-lib-forge-2.0.4+1.21.1.jar")],
    "hitmarkers": [(10062610,"tacz_hitmarkers-1.21.1-neoforge-1.0.0.jar")],
    "revive": [(8043123,"PlayerRevive_NEOFORGE_v2.1.1_mc1.21.1.jar"),(10218629,"CreativeCore_NEOFORGE_v2.13.58_mc1.21.1.jar")],
    "sound": [(5991573,"sound-physics-remastered-neoforge-1.21.1-1.4.8.jar")],
    "worldedit": [(5830452,"worldedit-mod-7.3.8.jar")],
    "lostcities": [(7014357,"lostcities-1.21-8.3.5.jar")],
    "culling": [(8942303,"entityculling-neoforge-1.11.2-mc1.21.1.jar")],
    "ferrite": [(5850121,"ferritecore-7.0.2-neoforge.jar")],
}
profile=sys.argv[1]
folder=Path(os.environ["RUNNER_TEMP"])/"compat"
evidence=Path("evidence/optional.txt")
evidence.parent.mkdir(exist_ok=True)
def note(line):
    print(line,flush=True)
    with evidence.open("a") as f: print(line,file=f)
note(f"{profile} {os.environ['GITHUB_SHA']}")
ids=[]
for num,name in profiles[profile]:
    jar=folder/name
    url=f"https://edge.forgecdn.net/files/{num//1000}/{num%1000}/{quote(name)}"
    subprocess.run(["curl","-gfsSL","--retry","2","--max-time","120","--proto","=https","--max-filesize","80000000",url,"-o",str(jar)],check=True)
    with zipfile.ZipFile(jar) as z:
        meta=tomllib.loads(z.read("META-INF/neoforge.mods.toml").decode("utf-8-sig"))
    mod=meta["mods"][0]["modId"]
    if not re.fullmatch("[a-z][a-z0-9_]{1,63}",mod): raise ValueError("bad mod id")
    ids.append(mod)
    note(f"{num} {name} {mod} sha256={hashlib.sha256(jar.read_bytes()).hexdigest()}")
    for dep in meta.get("dependencies",{}).get(mod,[]):
        if dep.get("type","required")=="required": note("requires "+str(dep.get("modId"))+" "+str(dep.get("versionRange")))
def replace(path,old,new):
    p=Path(path)
    s=p.read_text()
    if s.count(old)!=1: raise ValueError("Unexpected driver revision")
    p.write_text(s.replace(old,new))
replace("main/hosted-client.sh","    bash ci/mods.sh",'    test -s "$RUNNER_TEMP/compat/tacz.jar"')
marker='                require(ModList.get().isLoaded("tacz")'
checks=''.join(f'                require(ModList.get().isLoaded("{m}"), "Missing {m}");\n' for m in ids)
checks+=f'                LOG.info("BA_CLIENT OPTIONAL profile={profile} loaded={",".join(ids)}");\n'
replace("main/src/clientSmoke/java/org/brokenaccord/smoke/HostedClientSmoke.java",marker,checks+marker)


driver="main/src/clientSmoke/java/org/brokenaccord/smoke/HostedClientSmoke.java"
replace("main/hosted-combat.sh","bash ci/mods.sh",'test -s "$RUNNER_TEMP/compat/tacz.jar"')
before="                  COMBAT.begin(mc);".strip()
probe="""for (var k : mc.options.keyMappings) {
                    String key = k.getName().toLowerCase(java.util.Locale.ROOT);
                    if (key.matches(".*(move|lean|prone|crawl|slide|revive|hitmarker).*"))
                        LOG.info("BA_CLIENT KEY {} binding={}",key,k.saveString());
                }
                var vm=Runtime.getRuntime();
                LOG.info("BA_CLIENT MEMORY beforeCombatUsed={} committed={}",vm.totalMemory()-vm.freeMemory(),vm.totalMemory());
                var serverForAudit=mc.getSingleplayerServer();
                serverForAudit.execute(() -> {
                    var rootForAudit=serverForAudit.getCommands().getDispatcher().getRoot();
                    LOG.info("BA_CLIENT EDIT commands={} wand={} paste={}",rootForAudit.getChild("worldedit")!=null,rootForAudit.getChild("/wand")!=null,rootForAudit.getChild("/paste")!=null);
                    LOG.info("BA_CLIENT CITY dimensions={}",serverForAudit.levelKeys().stream().filter(k -> k.location().getNamespace().equals("lostcities")).count());
                });
                """
replace(driver,before,probe+before)
if profile in ("hitmarkers","control"):
    before="playerShots++;"
    replace(driver,before,"""if (playerShots < 3) {
                              try (var optionalFrame=Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                                  optionalFrame.writeToFile(Path.of(System.getenv("BA_CLIENT_HOME"),"aim"+playerShots+".png"));
                              }
                          }
                          """+before)
    replace("main/hosted-combat.sh",'log="$output/steps.log"',"""trap 'for aim in "$BA_CLIENT_HOME"/aim*.png; do if [[ -f "$aim" ]]; then cp "$aim" "$output/"; fi; done' EXIT
log="$output/steps.log" """)
