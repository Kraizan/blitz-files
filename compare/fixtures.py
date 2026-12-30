"""The search test set in Documents: its names, and whether MediaStore knows them.

make_fixtures.sh creates it and bench.py asks for its names, both from here, so they cannot differ.
"""
import functools
import os
import random
import subprocess
import sys

DOCUMENTS = "/storage/emulated/0/Documents"
FOLDER = "BlitzSearchTest"
ROOT = f"{DOCUMENTS}/{FOLDER}"
MARKER = ".blitz-search-fixtures"  # only a folder holding this was made by the script
INNER = "blitz_dummy.txt"          # the one file in each folder; it matches no query
COUNT = 72                         # of each kind: 24 rounds of 3 apps without a repeat
APPS = ("blitz", "samsung", "google")
CONSONANTS, VOWELS = "bcdfghjklmnpqrstvwxz", "aeiou"
LETTERS = 9
SHARED = 3                         # no two names have this many letters in a row in common


@functools.lru_cache
def words():
    """Made-up words, the same each time, all of one length and as unlike each other as possible.
    A forgiving search lists similar names too, and could put them above the one asked for."""
    source, used, chosen = random.Random(1), set(), []
    while len(chosen) < 2 * COUNT:
        name = "".join(source.choice(VOWELS if i % 2 else CONSONANTS) for i in range(LETTERS))
        parts = {name[i:i + SHARED] for i in range(LETTERS - SHARED + 1)}
        if len(parts) == LETTERS - SHARED + 1 and not parts & used:
            used |= parts
            chosen.append(name)
    return chosen


def file_name(index):
    return words()[index] + (".txt" if index % 2 == 0 else ".pdf")


def folder_name(index):
    return words()[COUNT + index]


def query(test, app, run):
    """What one run of one app searches for: no two samples of a session share a name."""
    index = (run - 1) * len(APPS) + APPS.index(app)
    if index >= COUNT:
        raise ValueError(f"the test set has names for {COUNT // len(APPS)} rounds only")
    return file_name(index) if test == "searchFile" else folder_name(index)


def paths():
    """Every file and folder MediaStore must list before a search can be timed."""
    wanted = [ROOT]
    for i in range(COUNT):
        wanted.append(f"{ROOT}/{file_name(i)}")
        wanted.append(f"{ROOT}/{folder_name(i)}")
        wanted.append(f"{ROOT}/{folder_name(i)}/{INNER}")
    return wanted


def adb(*args):
    return subprocess.run([os.environ.get("ADB", "adb"), *args], capture_output=True, text=True,
                          timeout=120, check=True).stdout


def indexed_paths(output):
    """The paths in the output of `content query --projection _data`."""
    return {line.split("_data=", 1)[1] for line in output.splitlines() if "_data=" in line}


def not_indexed(run=adb):
    """Which of the set MediaStore does not list. The query is limited to the set's own folder."""
    where = f"_data = '{ROOT}' OR _data LIKE '{ROOT}/%'"
    out = run("shell", "content query --uri content://media/external/file --projection _data"
                       f' --where "{where}"')
    have = indexed_paths(out)
    return [p for p in paths() if p not in have]


def main():
    command = sys.argv[1]
    if command == "files":
        print("\n".join(file_name(i) for i in range(COUNT)))
    elif command == "folders":
        print("\n".join(folder_name(i) for i in range(COUNT)))
    elif command == "missing":
        missing = not_indexed()
        print("\n".join(missing))
        sys.exit(1 if missing else 0)
    else:
        sys.exit("usage: fixtures.py files|folders|missing")


if __name__ == "__main__":
    main()
