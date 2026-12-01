#!/usr/bin/env python3
"""Проверка локализаций Android-приложения LibrePods.

Использование:
    python3 scripts/check_translations.py            # проверить
    python3 scripts/check_translations.py --strict   # падать на отсутствующих ключах

Код возврата 1, если найдена любая ошибка (несовпадение ключей не считается
ошибкой без --strict, но печатается как предупреждение).
"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

RES = Path(__file__).resolve().parent.parent / "android/app/src/main/res"
BASE = RES / "values/strings.xml"
KOTLIN_ROOT = Path(__file__).resolve().parent.parent / "android/app/src/main/java"

STRING_RE = re.compile(r'<string\s+name="([^"]+)"([^>]*)>(.*?)</string>', re.S)
ARG_RE = re.compile(r"%(?:\d+\$)?[sd]")
# aapt2 падает с "Invalid unicode escape sequence", если встречает
# неэкранированный апостроф: dall'ecosistema -> dall\'ecosistema
UNESCAPED_APOS_RE = re.compile(r"(?<!\\)'")


def load(path: Path) -> tuple[dict[str, str], set[str]]:
    """Возвращает (имя -> значение, множество непереводимых ключей)."""
    text = path.read_text(encoding="utf-8")
    values: dict[str, str] = {}
    nontranslatable: set[str] = set()
    for match in STRING_RE.finditer(text):
        name, attrs, value = match.group(1), match.group(2), match.group(3)
        if name in values:
            raise SystemExit(f"{path}: дубликат ключа {name!r}")
        values[name] = value
        if 'translatable="false"' in attrs:
            nontranslatable.add(name)
    return values, nontranslatable


def locale_dirs() -> list[Path]:
    dirs = sorted(p / "strings.xml" for p in RES.glob("values-*") if (p / "strings.xml").is_file())
    bad = [p.name for p in RES.glob("value-*")]
    if bad:
        print(f"ОШИБКА: неверные каталоги локалей (нужно values-<язык>): {bad}")
    return dirs


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--strict", action="store_true", help="требовать полный перевод")
    args = parser.parse_args()

    base, nontranslatable = load(BASE)
    errors = 0
    warnings = 0

    print(f"Базовый файл: {len(base)} строк ({len(nontranslatable)} непереводимых)")

    for path in locale_dirs():
        strings, _ = load(path)
        missing = [k for k in base if k not in nontranslatable and k not in strings]
        extra = [k for k in strings if k not in base]
        bad_args = []
        bad_apos = []
        raw_strings = STRING_RE.findall(path.read_text(encoding="utf-8"))
        for _name, _attrs, raw in raw_strings:
            if UNESCAPED_APOS_RE.search(raw):
                bad_apos.append(_name)
        for key, value in strings.items():
            if key not in base:
                continue
            if sorted(ARG_RE.findall(base[key])) != sorted(ARG_RE.findall(value)):
                bad_args.append(key)

        coverage = 100 * (len(base) - len(nontranslatable) - len(missing)) // max(
            1, len(base) - len(nontranslatable)
        )
        status = "ok" if not missing and not bad_args and not bad_apos else "проблемы"
        print(f"\n{path.parent.name}: {len(strings)} строк, покрытие {coverage}% — {status}")

        if missing:
            print(f"  отсутствует {len(missing)}: {', '.join(sorted(missing)[:10])}"
                  + (" …" if len(missing) > 10 else ""))
            if args.strict:
                errors += 1
            else:
                warnings += 1
        if extra:
            print(f"  предупреждение: лишние ключи (нет в values): {', '.join(sorted(extra))}")
            warnings += 1
        if bad_apos:
            print(f"  ОШИБКА: неэкранированный апостроф (aapt2 упадёт): "
                  f"{', '.join(sorted(bad_apos)[:10])}" + (" …" if len(bad_apos) > 10 else ""))
            errors += 1
        if bad_args:
            print(f"  ОШИБКА: не совпадают подстановки %s/%d: {', '.join(sorted(bad_args))}")
            errors += 1

    # каждый R.string.* в коде должен существовать
    used: dict[str, str] = {}
    for kt in KOTLIN_ROOT.rglob("*.kt"):
        for ref in re.findall(r"R\.string\.(\w+)", kt.read_text(encoding="utf-8")):
            used.setdefault(ref, str(kt.relative_to(KOTLIN_ROOT)))
    unknown = sorted(k for k in used if k not in base)
    if unknown:
        print(f"\nОШИБКА: {len(unknown)} R.string-ссылок без строки в values/strings.xml:")
        for key in unknown:
            print(f"  {key} (используется в {used[key]})")
        errors += 1
    else:
        print(f"\nВсе {len(used)} ссылок R.string.* в Kotlin-коде существуют.")

    unused = sorted(k for k in base if k not in used and not k.startswith("app_"))
    if unused:
        print(f"Примечание: {len(unused)} строк не используются из Kotlin "
              f"(могут применяться в манифесте/XML): {', '.join(unused[:8])}"
              + (" …" if len(unused) > 8 else ""))

    if errors:
        print(f"\nИтог: {errors} ошибок, {warnings} предупреждений")
        return 1
    print(f"\nИтог: ошибок нет, предупреждений: {warnings}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
