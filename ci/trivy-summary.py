import json, os, re, sys, urllib.request

# Usage: python3 trivy-summary.py <trivy report.json> [package-lock.json]
# Prints one line per vulnerable package with the lowest version that fixes all
# of its findings and, for npm, where it comes from in package-lock.json and
# which upgrade of a direct dependency actually clears it. Then prints the exact
# fix steps for the language that was scanned. The Explain Error plugin reads
# these lines, so a small local model only has to copy them.


def ver(v):
    return tuple(int(x) for x in re.findall(r"[0-9]+", str(v)))


def stable(f):
    return f and not re.search(r"(canary|alpha|beta|rc|pre|dev)", f, re.I)


report = json.load(open(sys.argv[1]))
lock_file = sys.argv[2] if len(sys.argv) > 2 else ""

# Trivy names what it scanned: go.mod is "gomod", requirements.txt is "pip", and so on.
LANGUAGES = {
    "gomod": "Go", "gobinary": "Go",
    "pip": "Python", "python-pkg": "Python", "poetry": "Python", "pipenv": "Python", "uv": "Python",
    "npm": "npm", "node-pkg": "npm", "yarn": "npm", "pnpm": "npm",
}

vulns = {}
language = {}
for result in report.get("Results") or []:
    lang = "OS" if result.get("Class") == "os-pkgs" else LANGUAGES.get(result.get("Type"), "other")
    for v in result.get("Vulnerabilities") or []:
        fixes = [f.strip() for f in v.get("FixedVersion", "").split(",") if stable(f.strip())]
        vulns.setdefault((v["PkgName"], v["InstalledVersion"]), []).append((v["Severity"], fixes))
        language[(v["PkgName"], v["InstalledVersion"])] = lang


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
npm_target = {}  # direct dependency -> version to set in package.json
fixed_by = {}  # nested package -> {(parent, parent version, new parent version): needs npm update}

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
                fixed_by.setdefault((name, installed), {})[(pname, pversion, popt)] = False
                good.append(popt + " (no longer depends on " + name + ")")
            elif re.fullmatch(r"[0-9]+[.][0-9]+[.][0-9]+", s) and ver(s) >= ver(need):
                fixed_by.setdefault((name, installed), {})[(pname, pversion, popt)] = False
                good.append(popt + " (pins " + name + " " + s + ")")
            elif re.fullmatch(r"[0-9]+[.][0-9]+[.][0-9]+", s):
                bad.append(popt + " (still pins " + name + " " + s + ")")
            else:
                fixed_by.setdefault((name, installed), {})[(pname, pversion, popt)] = True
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
        npm_target[(name, installed)] = min(ok, key=ver)


def pick(installed, options):
    # Stay on the installed major version when it has a fix, else the lowest one that does.
    same = [o for o in options if ver(o)[0] == ver(installed)[0]]
    return min(same or options, key=ver)


def fix_steps(lang, keys):
    # The exact steps for one language, and the packages that have no fixed version.
    steps, no_fix = [], [k for k in keys if not fixes_for[k]]
    keys = [k for k in keys if fixes_for[k]]
    want = {}
    for name, installed in keys:
        v = pick(installed, fixes_for[(name, installed)])
        if name not in want or ver(v) > ver(want[name]):
            want[name] = v
    folder = os.environ.get("SERVICE") or "service"

    if lang == "Go":
        std = want.pop("stdlib", None)
        if std:
            std = std.lstrip("v")
            steps.append('In go.mod, set the go version to "go ' + std + '".')
            steps.append('In the Dockerfile, set the builder image to "golang:' + std + '".')
        if want:
            mods = " ".join(n + "@v" + v.lstrip("v") for n, v in sorted(want.items()))
            steps.append('In the ' + folder + ' folder, run "go get ' + mods + '".')
        if steps:
            steps.append('In the ' + folder + ' folder, run "go mod tidy".')
            steps.append("Commit the changed files: go.mod, go.sum" + (" and Dockerfile." if std else "."))
    elif lang == "Python":
        for n, v in sorted(want.items()):
            steps.append('In requirements.txt, set "' + n + "==" + v + '".')
        if steps:
            steps.append("Commit requirements.txt.")
    elif lang == "npm":
        update, override = set(), {}
        for key in keys:
            name, installed = key
            if key in npm_target:
                steps.append('In package.json, set "' + name + '" to "' + npm_target[key] + '".')
                continue
            if any(n.startswith("Direct dependency") for n in notes[key]):
                steps.append('In package.json, set "' + name + '" to "' + want[name] + '".')
                continue
            how = [again for (p, pv, new), again in fixed_by.get(key, {}).items() if npm_target.get((p, pv)) == new]
            if how:
                if any(how):
                    update.add(name)
            else:
                override[name] = want[name]
        for n, v in sorted(override.items()):
            steps.append('In package.json, under "overrides", set "' + n + '" to "' + v + '".')
        if steps:
            steps.append('In the ' + folder + ' folder, run "npm install".')
        if update:
            steps.append('In the ' + folder + ' folder, run "npm update ' + " ".join(sorted(update)) + '".')
        if steps:
            steps.append("Commit package.json and package-lock.json.")
    elif lang == "OS" and want:
        names = sorted(want)
        shown = ", ".join(names[:8]) + (" and " + str(len(names) - 8) + " more" if len(names) > 8 else "")
        steps.append("Raise the base image tag in the Dockerfile to one that has the fixed system packages: " + shown + ".")
        steps.append("Commit the Dockerfile.")
    elif want:
        steps.append("Upgrade " + ", ".join(n + " to " + v for n, v in sorted(want.items())) + ".")
    return steps, no_fix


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

all_steps, unfixed, langs = [], [], []
for lang in ("Go", "Python", "npm", "OS", "other"):
    keys = sorted(k for k in vulns if language[k] == lang)
    if keys:
        steps, no_fix = fix_steps(lang, keys)
        all_steps += steps
        unfixed += no_fix
        langs.append({"OS": "system packages", "other": "other packages"}.get(lang, lang))
if unfixed:
    print("NO FIXED VERSION YET: " + ", ".join(n + " " + v for n, v in unfixed))
if all_steps:
    all_steps.append("Rerun the build.")
    print("RECOMMENDED FIX (" + " and ".join(langs) + "), the complete list of steps:")
    for number, step in enumerate(all_steps, 1):
        print(str(number) + ". " + step)
