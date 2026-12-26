import json, os, re, sys, urllib.request

# Usage: python3 trivy-summary.py <trivy report.json> [package-lock.json]
# Prints one line per vulnerable package with the lowest version that fixes all
# of its findings and, for npm, where it comes from in package-lock.json and
# which upgrade of a direct dependency actually clears it. The Explain Error
# plugin reads these lines, so a small local model gets the versions right.


def ver(v):
    return tuple(int(x) for x in re.findall(r"[0-9]+", str(v)))


def stable(f):
    return f and not re.search(r"(canary|alpha|beta|rc|pre|dev)", f, re.I)


report = json.load(open(sys.argv[1]))
lock_file = sys.argv[2] if len(sys.argv) > 2 else ""

vulns = {}
for result in report.get("Results") or []:
    for v in result.get("Vulnerabilities") or []:
        fixes = [f.strip() for f in v.get("FixedVersion", "").split(",") if stable(f.strip())]
        vulns.setdefault((v["PkgName"], v["InstalledVersion"]), []).append((v["Severity"], fixes))


def lowest_fixes(installed, findings):
    # For each major line, the lowest version that fixes every finding.
    majors = sorted({ver(f)[0] for _, fixes in findings for f in fixes})
    out = []
    for major in majors:
        needed = []
        for _, fixes in findings:
            same = [f for f in fixes if ver(f)[0] == major and ver(f) > ver(installed)]
            if same:
                needed.append(min(same, key=ver))
            elif not (fixes and major > max(ver(f)[0] for f in fixes)):
                break  # this major line has no fix for this finding
        else:
            if needed:
                out.append(max(needed, key=ver))
    return out


lock = {}
if lock_file and os.path.exists(lock_file):
    lock = json.load(open(lock_file)).get("packages") or {}


def deps_of(info):
    d = {}
    for k in ("dependencies", "optionalDependencies", "peerDependencies", "devDependencies"):
        d.update(info.get(k) or {})
    return d


def resolve(parent_path, name):
    # Where npm finds name when parent_path requires it: nearest node_modules upwards.
    base = parent_path
    while True:
        cand = (base + "/node_modules/" + name) if base else ("node_modules/" + name)
        if cand in lock:
            return cand
        if not base:
            return None
        base = base.rsplit("/node_modules/", 1)[0] if "/node_modules/" in base else ""


def parents(name, version):
    # Who requires this exact copy: [(parent name, parent version, spec)]; "" is the project.
    out = []
    for path, info in lock.items():
        spec = deps_of(info).get(name)
        if spec is None:
            continue
        child = resolve(path, name)
        if child and lock[child].get("version") == version:
            pname = path.split("node_modules/")[-1] if path else ""
            out.append((pname, info.get("version", ""), spec))
    return out


registry_cache = {}


def dep_spec_in(pkg, version, dep):
    # The version of dep that pkg@version asks for, from the npm registry.
    key = (pkg, version)
    if key not in registry_cache:
        try:
            with urllib.request.urlopen("https://registry.npmjs.org/" + pkg + "/" + version, timeout=10) as r:
                registry_cache[key] = json.load(r)
        except Exception:
            registry_cache[key] = None
    meta = registry_cache[key]
    if meta is None:
        return None
    return deps_of(meta).get(dep, "")


fixes_for = {key: lowest_fixes(key[1], f) for key, f in vulns.items()}
notes = {key: [] for key in vulns}
recommend = []

for (name, installed), options in sorted(fixes_for.items()):
    for pname, pversion, spec in parents(name, installed):
        if pname == "":
            notes[(name, installed)].append("Direct dependency in package.json.")
            continue
        exact = re.fullmatch(r"[0-9]+[.][0-9]+[.][0-9]+", spec.strip()) is not None
        notes[(name, installed)].append(
            "Not in package.json: pulled in by " + pname + " " + pversion + ", which "
            + ("pins exactly " if exact else "asks for ") + spec + ".")
        if (pname, pversion) not in fixes_for or not options:
            continue
        need = min(options, key=ver)
        good, bad = [], []
        for popt in fixes_for[(pname, pversion)]:
            s = dep_spec_in(pname, popt, name)
            if s is None:
                continue
            if s == "":
                good.append(popt + " (no longer depends on " + name + ")")
            elif re.fullmatch(r"[0-9]+[.][0-9]+[.][0-9]+", s) and ver(s) >= ver(need):
                good.append(popt + " (pins " + name + " " + s + ")")
            elif re.fullmatch(r"[0-9]+[.][0-9]+[.][0-9]+", s):
                bad.append(popt + " (still pins " + name + " " + s + ")")
            else:
                good.append(popt + " (allows " + name + " " + s + ", run npm update " + name + " after)")
        if good:
            notes[(name, installed)].append(
                "Fix it by upgrading " + pname + " to " + " or ".join(good)
                + ", not by adding " + name + " to package.json.")
        if bad:
            notes[(pname, pversion)].append(
                "Only some of these also fix " + name + ": " + "; ".join(bad) + " does NOT.")

for (name, installed), options in sorted(fixes_for.items()):
    if not any(n.startswith("Direct dependency") for n in notes[(name, installed)]):
        continue
    blocked = [n for n in notes[(name, installed)] if "does NOT" in n]
    ok = [o for o in options if not any(o + " (still pins" in n for n in blocked)]
    if ok:
        recommend.append(name + " " + installed + " -> " + min(ok, key=ver) + " in package.json")
    else:
        recommend.append(name + " " + installed + ": no single version clears every finding")

print("TRIVY SUMMARY (one line per package):")
for (name, installed), options in sorted(fixes_for.items()):
    sev = "/".join(sorted({s for s, _ in vulns[(name, installed)]}))
    line = name + " " + installed + ": " + str(len(vulns[(name, installed)])) + (" finding (" if len(vulns[(name, installed)]) == 1 else " findings (") + sev + "). "
    if options:
        line += "Lowest versions that fix ALL of them: " + " or ".join(options) + "."
        if ver(installed)[0] not in [ver(o)[0] for o in options]:
            line += " No fix in the installed " + str(ver(installed)[0]) + ".x line."
    else:
        line += "No single version fixes all of them."
    if name == "stdlib":
        line += " This is the Go standard library: raise the go version in go.mod and the golang builder image tag."
    print(" ".join([line] + notes[(name, installed)]))
if recommend:
    print("RECOMMENDED FIX (clears the gate): " + "; ".join(recommend))
