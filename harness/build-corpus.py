#!/usr/bin/env python3
"""Collect every GraphQL document in the repository's tests into one NUL-separated corpus file.

    harness/build-corpus.py out.corpus

Sources: contract fixtures (run :contract-tests:compileYamlFixtures first), .graphql/.graphqls resources and
multi-line strings in the Spock specs.
"""
import json, pathlib, re, sys

root = pathlib.Path(__file__).resolve().parent.parent
documents = {}


def add(text):
    if isinstance(text, str) and "\0" not in text and 0 < len(text) < 400_000 and re.search(r"[{(\[\"$@!]|^\s*\w+\s*$", text):
        documents.setdefault(text)


def walk(value):
    if isinstance(value, dict):
        for item in value.values():
            walk(item)
    elif isinstance(value, list):
        for item in value:
            walk(item)
    else:
        add(value)


for path in sorted((root / "contract-tests/build/generated/contract-fixtures").rglob("*.json")):
    walk(json.loads(path.read_text()))
for path in sorted((root / "src/test").rglob("*.graphql*")):
    if path.stat().st_size < 400_000:
        add(path.read_text(errors="replace"))
for path in sorted(root.glob("src/test/groovy/**/*.groovy")):
    source = path.read_text()
    for match in re.finditer(r"'''(.*?)'''|\"\"\"(.*?)\"\"\"", source, re.S):
        add((match.group(1) or match.group(2) or "").replace("\\\\", "\\"))
    for match in re.finditer(r"(?<!['\"])['\"]([^'\"\n]*\{[^'\"\n]*)['\"]", source):
        add(match.group(1))

pathlib.Path(sys.argv[1]).write_text("\0".join(documents), encoding="utf-8", errors="surrogatepass")
print(f"{len(documents)} documents")
