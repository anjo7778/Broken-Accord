"""Read published distribution metadata on hosted runners. Never load mod code."""
import hashlib
import io
import json
import os
import re
import tomllib
import urllib.parse
import urllib.request
import zipfile

if os.environ.get("GITHUB_ACTIONS") != "true":
    raise SystemExit("GitHub Actions only")

def fetch(url):
    req = urllib.request.Request(url, headers={"User-Agent": "anjo7778/Broken-Accord field-review/1"})
    with urllib.request.urlopen(req, timeout=40) as response:
        data = response.read(120_000_001)
        if len(data) > 120_000_000:
            raise ValueError("review limit")
        return data

def obtain(source):
    if source == "unofficial":
        project = json.loads(fetch("https://api.cfwidget.com/1909700"))
        files = project["files"]
        for f in files[:5]:
            print("Listed", f["id"], repr(f["name"]), repr(f.get("display")), f.get("versions"))
        if not files:
            raise ValueError("metadata feed returned no release files")
        file = next((f for f in files if "1.21.1" in str(f.get("versions")) or "1.21.1" in f["name"]), None)
        if not file:
            raise ValueError("no 1.21.1 metadata")
        name = file["name"]
        if not re.fullmatch(r"[A-Za-z0-9. _+()-]+[.]jar", name):
            raise ValueError("unexpected filename")
        source = (int(file["id"]), name)
    if isinstance(source, tuple):
        file_id, name = source
        return fetch(f"https://edge.forgecdn.net/files/{file_id//1000}/{file_id%1000}/{urllib.parse.quote(name)}")
    info = json.loads(fetch("https://api.modrinth.com/v2/" + source))
    if "neoforge" not in info["loaders"] or "1.21.1" not in info["game_versions"]:
        raise ValueError("wrong game or loader")
    entry = next(f for f in info["files"] if f["primary"])
    print(entry["filename"], info["id"])
    if not entry["url"].startswith("https://cdn.modrinth.com/"):
        raise ValueError("unexpected CDN")
    data = fetch(entry["url"])
    if hashlib.sha512(data).hexdigest() != entry["hashes"]["sha512"]:
        raise ValueError("hash mismatch")
    return data

candidates = {
    "Recruits x TaCZ": (10298553, "recruitstacz-neoforge-1.21.1-1.6.0.jar"),
    "TaCZ Recruits port": "unofficial",
    "SmartBrainLib": "version/O5EpeqI3",
    "Lithium": "version/RXHf27Wv",
    "Expanded": (10610652, "dochi_warfare_expanded-0.3.6-neoforge-1.21.1.jar"),
    "Movement": (8661706, "[TACZ] Movement-mc1.21.1-1.0.3.jar"),
    "First Aid New": "project/first-aid-new/version/1.3.8%2Bneoforge1.21.1",
    "First Aid Enhanced": (9139302, "first-aid-enhanced-neoforge-1.21.1-2.0.0.jar"),
    "Physics Mod": (7667903, "physics-mod-3.0.25-mc-1.21.1-neoforge.jar"),
    "TNT Logic": "version/vyCpGiVp",
    "Gore Ragdoll": (10667466, "gore-ragdoll-0.6.1-neoforge-mc1.21.1.jar"),
}
missing = []
for label, source in candidates.items():
    print("Review", label)
    try:
        data = obtain(source)
        print("SHA256", hashlib.sha256(data).hexdigest())
        with zipfile.ZipFile(io.BytesIO(data)) as jar:
            meta = tomllib.loads(jar.read("META-INF/neoforge.mods.toml").decode())
            for mod in meta["mods"]:
                print("Mod", mod["modId"], mod["version"])
                for dep in meta.get("dependencies", {}).get(mod["modId"], []):
                    if dep.get("type", "required") != "optional":
                        print("Dependency", dep["modId"], dep.get("versionRange"), dep.get("side"))
            names = sorted({x.split("/")[-1][:-6] for x in jar.namelist()
                if x.endswith(".class") and "$" not in x and re.search(
                    r"(firstaid|tacz|shootgoal|recruitgun|revive|bodypart|sensor|strafe|walktarget|prone|leaning|physicsmod|collapse|gimmicktimeline|npcdeployment|pathnode)", x.split("/")[-1], re.I)})
            print("Indicators", ", ".join(names[:20]))
    except Exception as exc:
        print("::warning::", label, str(exc))
        missing.append(label)
if missing:
    raise SystemExit("Incomplete review: " + ", ".join(missing))
