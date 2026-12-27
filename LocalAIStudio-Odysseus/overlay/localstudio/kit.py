"""Exact answers for the things a language model gets wrong when it works them out in its head:
arithmetic, unit conversion, dates, counting and sorting text, totals from a spreadsheet, and
random picks.

Everything here is plain arithmetic on what it is given. Nothing is written anywhere and nothing
goes on a network. The one function that opens a file (table) only reads it, and only inside the
user's own folder (or Demi Lab's made-up test folder).
"""
from __future__ import annotations

import ast
import base64
import csv
import datetime as dt
import difflib
import hashlib
import io
import math
import re
import secrets
import statistics
import urllib.parse
import uuid
from fractions import Fraction
from pathlib import Path


class KitError(ValueError):
    """A message meant for the model: says what was wrong and how to ask instead."""


# ---- numbers ---------------------------------------------------------------------------------------

def _show(x) -> str:
    """A number the way a person writes it: exact where it can be, no float noise."""
    if isinstance(x, bool):
        return "true" if x else "false"
    if isinstance(x, complex):
        raise KitError("That has no real-number answer (for example the square root of a negative number).")
    if isinstance(x, Fraction):
        if x.denominator == 1:
            return f"{x.numerator:,}" if abs(x.numerator) >= 10000 else str(x.numerator)
        d = x.denominator
        while d % 2 == 0:
            d //= 2
        while d % 5 == 0:
            d //= 5
        if d == 1 and x.denominator < 10 ** 15:      # ends after a few decimals: show all of them, exactly
            digits = 0
            while (10 ** digits) % x.denominator:
                digits += 1
            whole, rest = divmod(abs(x.numerator) * 10 ** digits // x.denominator, 10 ** digits)
            return ("-" if x < 0 else "") + (f"{whole:,}" if whole >= 10000 else str(whole)) + "." + str(rest).rjust(digits, "0")
        return _show(float(x))
    if isinstance(x, int):
        return f"{x:,}" if abs(x) >= 10000 else str(x)
    if isinstance(x, float):
        if math.isnan(x) or math.isinf(x):
            raise KitError("That has no finite answer (division by zero, or a number too large).")
        if x == int(x) and abs(x) < 1e15:
            return _show(int(x))
        if abs(x) >= 1e15 or (abs(x) < 1e-6 and x != 0):
            return f"{x:.10g}"
        text = f"{x:,.10f}".rstrip("0").rstrip(".")
        lead = len(text.replace(",", "").replace("-", "").split(".")[0].lstrip("0"))
        if "." in text and lead + len(text.split(".")[1]) > 12:
            text = f"{x:,.{max(0, 12 - lead)}f}".rstrip("0").rstrip(".")
        return text
    return str(x)


def _num(x):
    if isinstance(x, bool):
        raise KitError("true and false are not numbers here.")
    if isinstance(x, (int, Fraction, float)):
        return x
    raise KitError("Only numbers can be calculated.")


def _f(x) -> float:
    try:
        return float(_num(x))
    except OverflowError:
        raise KitError("That number is too large.")


def _wrap1(fn):
    def call(x):
        try:
            return fn(_f(x))
        except (ValueError, OverflowError):
            raise KitError("That has no real-number answer (check the value given to the function).")
    return call


def _whole(x, name) -> int:
    x = _num(x)
    if isinstance(x, float) and x == int(x):
        x = int(x)
    if isinstance(x, Fraction) and x.denominator == 1:
        x = x.numerator
    if not isinstance(x, int):
        raise KitError(f"{name} needs whole numbers.")
    return x


def _many(args):
    if len(args) == 1 and isinstance(args[0], (list, tuple)):
        args = tuple(args[0])
    if not args:
        raise KitError("Give at least one number.")
    return [_num(a) for a in args]


def _round(x, places=0):
    places = _whole(places, "round")
    x = _num(x)
    q = Fraction(x).limit_denominator(10 ** 18) if isinstance(x, float) else Fraction(x)
    scale = Fraction(10) ** places
    v = q * scale
    n = math.floor(v + Fraction(1, 2)) if v >= 0 else -math.floor(-v + Fraction(1, 2))     # halves round away from zero
    out = Fraction(n) / scale
    return out.numerator if out.denominator == 1 else out


def _fact(x):
    n = _whole(x, "factorial")
    if n < 0 or n > 2000:
        raise KitError("factorial works for whole numbers from 0 to 2000.")
    return math.factorial(n)


def _root(x, n=2):
    x, n = _f(x), _f(n)
    if n == 0:
        raise KitError("There is no zeroth root.")
    if x < 0:
        if n == int(n) and int(n) % 2 == 1:
            return -((-x) ** (1.0 / n))
        raise KitError("An even root of a negative number is not a real number.")
    r = x ** (1.0 / n)
    return round(r) if abs(r - round(r)) < 1e-9 and round(r) ** int(n) == x and n == int(n) else r


_FUNCS = {
    "sqrt": lambda x: _root(x, 2), "cbrt": lambda x: _root(x, 3), "root": _root,
    "abs": lambda x: abs(_num(x)), "round": _round,
    "floor": lambda x: math.floor(_num(x)), "ceil": lambda x: math.ceil(_num(x)),
    "trunc": lambda x: math.trunc(_num(x)),
    "min": lambda *a: min(_many(a)), "max": lambda *a: max(_many(a)), "sum": lambda *a: sum(_many(a)),
    "avg": lambda *a: Fraction(sum(Fraction(v).limit_denominator(10 ** 18) if isinstance(v, float) else Fraction(v) for v in _many(a)), len(_many(a))),
    "median": lambda *a: statistics.median(_many(a)),
    "stdev": lambda *a: statistics.stdev([_f(v) for v in _many(a)]) if len(_many(a)) > 1 else 0,
    "ln": _wrap1(math.log), "log10": _wrap1(math.log10), "log2": _wrap1(math.log2), "exp": _wrap1(math.exp),
    "log": lambda x, base=None: _wrap1(math.log10)(x) if base is None else _wrap1(lambda v: math.log(v, _f(base)))(x),
    "sin": _wrap1(math.sin), "cos": _wrap1(math.cos), "tan": _wrap1(math.tan),
    "asin": _wrap1(math.asin), "acos": _wrap1(math.acos), "atan": _wrap1(math.atan),
    "sind": _wrap1(lambda v: math.sin(math.radians(v))), "cosd": _wrap1(lambda v: math.cos(math.radians(v))),
    "tand": _wrap1(lambda v: math.tan(math.radians(v))),
    "degrees": _wrap1(math.degrees), "radians": _wrap1(math.radians),
    "factorial": _fact,
    "gcd": lambda *a: math.gcd(*[_whole(v, "gcd") for v in _many(a)]),
    "lcm": lambda *a: math.lcm(*[_whole(v, "lcm") for v in _many(a)]),
    "comb": lambda n, k: math.comb(_whole(n, "comb"), _whole(k, "comb")),
    "perm": lambda n, k: math.perm(_whole(n, "perm"), _whole(k, "perm")),
    "pow": lambda a, b: _power(a, b),
}
_FUNCS["mean"] = _FUNCS["average"] = _FUNCS["avg"]
_FUNCS["ceiling"] = _FUNCS["ceil"]
_NAMES = {"pi": math.pi, "e": math.e, "tau": math.tau}


def _power(a, b):
    a, b = _num(a), _num(b)
    if isinstance(b, Fraction) and b.denominator == 1:
        b = b.numerator
    if isinstance(b, int) and not isinstance(a, float):
        if abs(b) > 5000 or (abs(b) > 1 and abs(Fraction(a)) > 1 and abs(b) * max(1, math.log10(abs(float(a)) + 1)) > 20000):
            raise KitError("That power is too large to work out.")
        if a == 0 and b < 0:
            raise KitError("Zero cannot be raised to a negative power.")
        return Fraction(a) ** b if isinstance(a, Fraction) or b < 0 else a ** b
    try:
        out = _f(a) ** _f(b)
    except (OverflowError, ZeroDivisionError):
        raise KitError("That power has no finite answer.")
    if isinstance(out, complex):
        raise KitError("That power is not a real number (a negative number to a fractional power).")
    return out


_ENV: dict = {}          # values of a table row's columns while a column formula is worked out


def _eval(node):
    if isinstance(node, ast.Expression):
        return _eval(node.body)
    if isinstance(node, ast.Constant):
        v = node.value
        if isinstance(v, bool) or not isinstance(v, (int, float)):
            raise KitError("Only numbers can be calculated.")
        if isinstance(v, float) and math.isfinite(v) and 1e-12 < abs(v) < 1e15:
            return Fraction(repr(v))          # 2.675 means exactly 2.675, not the nearest binary float
        return v
    if isinstance(node, ast.Name):
        if node.id in _ENV:
            return _ENV[node.id]
        if node.id.lower() in _NAMES:
            return _NAMES[node.id.lower()]
        raise KitError(f"'{node.id}' is not a number. Put the numbers themselves into the expression.")
    if isinstance(node, ast.UnaryOp) and isinstance(node.op, (ast.USub, ast.UAdd)):
        v = _num(_eval(node.operand))
        return -v if isinstance(node.op, ast.USub) else v
    if isinstance(node, ast.BinOp):
        a, b = _num(_eval(node.left)), _num(_eval(node.right))
        op = node.op
        if isinstance(op, ast.Pow):
            return _power(a, b)
        if isinstance(op, (ast.Div, ast.FloorDiv, ast.Mod)) and b == 0:
            raise KitError("Division by zero has no answer.")
        if isinstance(op, ast.Add):
            return a + b
        if isinstance(op, ast.Sub):
            return a - b
        if isinstance(op, ast.Mult):
            return a * b
        if isinstance(op, ast.Div):
            if isinstance(a, float) or isinstance(b, float):
                return a / b
            return Fraction(a) / Fraction(b)
        if isinstance(op, ast.FloorDiv):
            return a // b
        if isinstance(op, ast.Mod):
            return a % b
        raise KitError("That operator is not supported. Use + - * / ** % and brackets.")
    if isinstance(node, ast.Call) and isinstance(node.func, ast.Name) and not node.keywords:
        fn = _FUNCS.get(node.func.id.lower())
        if not fn:
            raise KitError(f"There is no function '{node.func.id}'. Available: " + ", ".join(sorted(_FUNCS)) + ".")
        args = [_eval(a) for a in node.args]
        try:
            return fn(*args)
        except KitError:
            raise
        except TypeError:
            raise KitError(f"'{node.func.id}' was given the wrong number of values.")
        except (ValueError, statistics.StatisticsError):
            raise KitError(f"'{node.func.id}' cannot be worked out for those values.")
    if isinstance(node, (ast.List, ast.Tuple)):
        return [_eval(e) for e in node.elts]
    if isinstance(node, ast.Compare) and len(node.ops) == 1:
        a, b = _num(_eval(node.left)), _num(_eval(node.comparators[0]))
        op = node.ops[0]
        table = {ast.Gt: a > b, ast.GtE: a >= b, ast.Lt: a < b, ast.LtE: a <= b, ast.Eq: a == b, ast.NotEq: a != b}
        if type(op) in table:
            return bool(table[type(op)])
    raise KitError("That could not be read as arithmetic. Use numbers, + - * / ** % and brackets, "
                   "for example (1250 * 12) / 7 or 15% of 80.")


_UNIT_GROUPS = {
    "length": {"mm": 0.001, "cm": 0.01, "m": 1, "km": 1000, "in": 0.0254, "ft": 0.3048, "yd": 0.9144, "mi": 1609.344,
               "nmi": 1852, "um": 1e-6, "nm": 1e-9},
    "mass": {"mg": 1e-6, "g": 0.001, "kg": 1, "t": 1000, "oz": 0.028349523125, "lb": 0.45359237, "st": 6.35029318,
             "ton": 907.18474, "ug": 1e-9},
    "volume": {"ml": 0.001, "l": 1, "cl": 0.01, "dl": 0.1, "m3": 1000, "tsp": 0.00492892159375, "tbsp": 0.01478676478125,
               "floz": 0.0295735295625, "cup": 0.2365882365, "pt": 0.473176473, "qt": 0.946352946, "gal": 3.785411784,
               "ukgal": 4.54609, "ukpt": 0.56826125, "cm3": 0.001, "in3": 0.016387064, "ft3": 28.316846592},
    "area": {"mm2": 1e-6, "cm2": 1e-4, "m2": 1, "km2": 1e6, "in2": 0.00064516, "ft2": 0.09290304, "yd2": 0.83612736,
             "mi2": 2589988.110336, "acre": 4046.8564224, "ha": 10000},
    "speed": {"m/s": 1, "km/h": 1 / 3.6, "mph": 0.44704, "kn": 0.514444444444, "ft/s": 0.3048},
    "time": {"ms": 0.001, "s": 1, "min": 60, "h": 3600, "day": 86400, "week": 604800, "year": 31557600,
             "month": 2629800},
    "data": {"bit": 0.125, "b": 1, "kb": 1000, "mb": 1e6, "gb": 1e9, "tb": 1e12, "pb": 1e15,
             "kib": 1024, "mib": 1024 ** 2, "gib": 1024 ** 3, "tib": 1024 ** 4},
    "energy": {"j": 1, "kj": 1000, "cal": 4.184, "kcal": 4184, "wh": 3600, "kwh": 3.6e6, "btu": 1055.05585262},
    "pressure": {"pa": 1, "kpa": 1000, "bar": 1e5, "psi": 6894.757293168, "atm": 101325, "mmhg": 133.322387415},
    "power": {"w": 1, "kw": 1000, "hp": 745.69987158227, "mw": 1e6},
    "angle": {"deg": math.pi / 180, "rad": 1, "turn": 2 * math.pi},
}
_UNIT_ALIASES = {
    "millimeter": "mm", "millimetre": "mm", "centimeter": "cm", "centimetre": "cm", "meter": "m", "metre": "m",
    "kilometer": "km", "kilometre": "km", "inch": "in", "inches": "in", '"': "in", "foot": "ft", "feet": "ft", "'": "ft",
    "yard": "yd", "mile": "mi", "nautical mile": "nmi", "micron": "um", "micrometer": "um", "nanometer": "nm",
    "milligram": "mg", "gram": "g", "kilogram": "kg", "kilo": "kg", "tonne": "t", "metric ton": "t", "ounce": "oz",
    "pound": "lb", "lbs": "lb", "stone": "st", "short ton": "ton", "microgram": "ug", "mcg": "ug",
    "milliliter": "ml", "millilitre": "ml", "liter": "l", "litre": "l", "centiliter": "cl", "deciliter": "dl",
    "cubic meter": "m3", "cubic metre": "m3", "teaspoon": "tsp", "tablespoon": "tbsp", "fluid ounce": "floz",
    "fl oz": "floz", "fl. oz": "floz", "pint": "pt", "quart": "qt", "gallon": "gal", "us gallon": "gal",
    "uk gallon": "ukgal", "imperial gallon": "ukgal", "uk pint": "ukpt", "imperial pint": "ukpt", "cc": "cm3",
    "cubic centimeter": "cm3", "cubic inch": "in3", "cubic foot": "ft3", "cubic feet": "ft3",
    "square millimeter": "mm2", "square centimeter": "cm2", "square meter": "m2", "square metre": "m2", "sqm": "m2",
    "sq m": "m2", "square kilometer": "km2", "square kilometre": "km2", "sq km": "km2", "square inch": "in2",
    "sq in": "in2", "square foot": "ft2", "square feet": "ft2", "sqft": "ft2", "sq ft": "ft2", "square yard": "yd2",
    "sq yd": "yd2", "square mile": "mi2", "sq mi": "mi2", "hectare": "ha",
    "mps": "m/s", "meters per second": "m/s", "metres per second": "m/s", "kph": "km/h", "kmh": "km/h", "kmph": "km/h",
    "kilometers per hour": "km/h", "kilometres per hour": "km/h", "miles per hour": "mph", "knot": "kn", "kt": "kn",
    "kts": "kn", "fps": "ft/s", "feet per second": "ft/s",
    "millisecond": "ms", "msec": "ms", "second": "s", "sec": "s", "minute": "min", "hour": "h", "hr": "h", "hrs": "h",
    "d": "day", "wk": "week", "yr": "year", "mo": "month",
    "bits": "bit", "byte": "b", "kilobyte": "kb", "megabyte": "mb", "gigabyte": "gb", "terabyte": "tb",
    "petabyte": "pb", "kibibyte": "kib", "mebibyte": "mib", "gibibyte": "gib", "tebibyte": "tib",
    "joule": "j", "kilojoule": "kj", "calorie": "cal", "kilocalorie": "kcal", "watt hour": "wh",
    "kilowatt hour": "kwh", "kw h": "kwh",
    "pascal": "pa", "kilopascal": "kpa", "atmosphere": "atm", "torr": "mmhg",
    "watt": "w", "kilowatt": "kw", "horsepower": "hp", "megawatt": "mw",
    "degree": "deg", "degrees": "deg", "°": "deg", "radian": "rad",
}
_TEMPS = {"c": "c", "celsius": "c", "centigrade": "c", "°c": "c", "degc": "c", "f": "f", "fahrenheit": "f", "°f": "f",
          "degf": "f", "k": "k", "kelvin": "k"}


def _unit(name: str):
    """(group, key) for a unit as people write it, or None."""
    raw = str(name or "").strip().strip(".")
    low = re.sub(r"\s+", " ", raw.lower()).replace("²", "2").replace("³", "3").replace("^", "")
    low = low.replace("degrees ", "").replace("degree ", "") if low.split(" ")[0] in ("degrees", "degree") and len(low.split(" ")) > 1 else low
    if low in _TEMPS:
        return "temperature", _TEMPS[low]
    if raw in ("B", "KB", "MB", "GB", "TB", "PB", "KiB", "MiB", "GiB", "TiB", "Mb", "Gb", "Kb", "kb"):
        if raw in ("Mb", "Gb", "Kb"):            # a small b is bits: megabits, not megabytes
            return "data", {"Kb": "kbit", "Mb": "mbit", "Gb": "gbit"}[raw]
    for cand in (low, low.rstrip("s"), low[:-2] if low.endswith("es") else low):
        cand = _UNIT_ALIASES.get(cand, cand)
        for group, units in _UNIT_GROUPS.items():
            if cand in units:
                return group, cand
    return None


_UNIT_GROUPS["data"].update({"kbit": 125, "mbit": 125000, "gbit": 125e6})
_UNIT_ALIASES.update({"kilobit": "kbit", "megabit": "mbit", "gigabit": "gbit", "mbps": "mbit", "kbps": "kbit", "gbps": "gbit"})


def convert(value, src: str, dst: str):
    a, b = _unit(src), _unit(dst)
    if not a or not b:
        bad = src if not a else dst
        raise KitError(f"'{bad}' is not a unit this tool knows. It knows length, weight, volume, area, speed, time, "
                       "data size, energy, pressure, power, angle and temperature units (not currencies: those need live rates).")
    if a[0] != b[0]:
        raise KitError(f"'{src}' measures {a[0]} and '{dst}' measures {b[0]}; one cannot be turned into the other.")
    v = _f(value)
    if a[0] == "temperature":
        k = {"c": v + 273.15, "f": (v - 32) * 5 / 9 + 273.15, "k": v}[a[1]]
        return {"c": k - 273.15, "f": (k - 273.15) * 9 / 5 + 32, "k": k}[b[1]]
    units = _UNIT_GROUPS[a[0]]
    return v * units[a[1]] / units[b[1]]


def _prepare(text: str) -> str:
    s = str(text).strip().rstrip("=?").strip()
    s = (s.replace("×", "*").replace("·", "*").replace("÷", "/").replace("−", "-").replace("–", "-").replace("^", "**")
          .replace("π", "pi").replace("√", "sqrt"))
    s = re.sub(r"(?<=\d)[  ](?=\d{3}\b)", "", s)                     # 12 500 -> 12500
    # thousands separators (1,250,000), but not the commas between a function's values: max(1,200)
    out, depth_fn, stack, i = [], 0, [], 0
    while i < len(s):
        ch = s[i]
        if ch == "(":
            j = i - 1
            while j >= 0 and s[j] == " ":
                j -= 1
            stack.append(j >= 0 and (s[j].isalpha() or s[j] == "_"))
        elif ch == ")" and stack:
            stack.pop()
        if ch == "," and not any(stack) and i > 0 and s[i - 1].isdigit() and re.match(r"\d{3}(?!\d)", s[i + 1:i + 5] or ""):
            i += 1
            continue
        out.append(ch)
        i += 1
    s = "".join(out)
    s = re.sub(r"[$€£¥]\s*(?=[\d.])", "", s)
    # "80 + 15%" means 15% more than 80: as the whole sum, or as a bracket holding one number and a percent.
    num = r"\d+(?:\.\d+)?"
    s = re.sub(rf"\(\s*({num})\s*([+-])\s*({num})\s*%\s*\)", r"((\1)*(1\2\3/100))", s)
    m = re.fullmatch(rf"(.*[\d)])\s*([+-])\s*({num})\s*%", s)
    if m and "%" not in m.group(1):
        _READ_AS.append(f"read as {m.group(3)}% {'more' if m.group(2) == '+' else 'less'} than {m.group(1).strip()}")
        s = f"({m.group(1)})*(1{m.group(2)}{m.group(3)}/100)"
    elif re.search(rf"[+-]\s*{num}\s*%(?!\s*of\b)(?!\s*[\d(])", s, flags=re.I):
        raise KitError("It is not clear what that percent is a percent OF. Write it out: for 15% more than 80 use "
                       "80 * 1.15, for 15% less use 80 * 0.85, and for 15% of 80 use 80 * 0.15.")
    s = re.sub(r"(\d+(?:\.\d+)?)\s*%\s*of\b", r"(\1/100)*", s, flags=re.I)        # 15% of 80
    s = re.sub(r"(\d+(?:\.\d+)?)\s*%(?!\s*[\d(a-zA-Z])", r"(\1/100)", s)            # 15% on its own
    s = re.sub(r"\bmod\b", "%", s, flags=re.I)
    s = re.sub(r"(\d+(?:\.\d+)?|\))\s*!", lambda m: f"factorial({m.group(1)})" if m.group(1) != ")" else m.group(0), s)
    s = re.sub(r"\b(squared)\b", "**2", s, flags=re.I)
    s = re.sub(r"\b(cubed)\b", "**3", s, flags=re.I)
    s = re.sub(r"\b(times|multiplied by|x)\b(?=\s*[\d(])", "*", s, flags=re.I)
    s = re.sub(r"\b(divided by|over)\b", "/", s, flags=re.I)
    s = re.sub(r"\bplus\b", "+", s, flags=re.I)
    s = re.sub(r"\bminus\b", "-", s, flags=re.I)
    s = re.sub(r"\bto the power of\b", "**", s, flags=re.I)
    s = re.sub(r"(?<=[\d)])\s*(?=\()", "*", s) if not re.search(r"[a-zA-Z_]\s*\(", s) else re.sub(r"(?<=\d)\s*(?=\()", "*", s)
    s = re.sub(r"(?<![\w.])0+(?=\d)", "", s)                                        # 007 is 7, not a syntax error
    return s


_CONVERT = re.compile(r"^(?P<expr>.+?)\s*(?P<src>°?[a-zA-Z\"'°µ][a-zA-Z0-9 /.²³^\"'°]*?)\s+(?:in|to|into|as|->|=)\s+(?P<dst>°?[a-zA-Z\"'°µ][a-zA-Z0-9 /.²³^°]*)$")


_READ_AS: list = []       # how an ambiguous percent was read, said back with the answer


def calculate_one(text: str) -> str:
    raw = str(text or "").strip()
    del _READ_AS[:]
    if not raw:
        raise KitError("Give an expression, for example 1250 * 12 / 7.")
    if len(raw) > 2000:
        raise KitError("That expression is too long.")
    m = _CONVERT.match(raw)
    if m and re.fullmatch(r"(usd|eur|gbp|jpy|cad|aud|chf|cny|inr|mxn|dollars?|euros?|yen|bitcoin|btc)", m.group("dst").strip().lower()):
        raise KitError("Currencies cannot be converted here: exchange rates change daily and this tool works offline.")
    if m and _unit(m.group("src")) and _unit(m.group("dst")):
        value = _calc(m.group("expr"))
        out = convert(value, m.group("src"), m.group("dst"))
        return f"{_show(value)} {m.group('src').strip()} = {_show(out)} {m.group('dst').strip()}"
    value = _calc(raw)
    text_out = _show(value)
    if isinstance(value, Fraction) and value.denominator != 1 and value.denominator <= 10 ** 6 and "." in text_out:
        d = value.denominator
        while d % 2 == 0:
            d //= 2
        while d % 5 == 0:
            d //= 5
        if d != 1:
            text_out += f" (exactly {value.numerator}/{value.denominator})"
    if _READ_AS:
        text_out += f" ({_READ_AS[0]})"
    return f"{raw} = {text_out}"


def _calc(expr: str):
    s = _prepare(expr)
    try:
        tree = ast.parse(s, mode="eval")
    except SyntaxError:
        raise KitError(f"'{str(expr)[:80]}' could not be read as arithmetic. Use numbers, + - * / ** % and brackets, "
                       "for example (1250 * 12) / 7, 15% of 80, sqrt(2), or 5 miles in km.")
    if sum(1 for _ in ast.walk(tree)) > 400:
        raise KitError("That expression is too long.")
    try:
        return _eval(tree)
    except RecursionError:
        raise KitError("That expression is nested too deeply.")
    except OverflowError:
        raise KitError("That number is too large.")
    except ZeroDivisionError:
        raise KitError("Division by zero has no answer.")


def calculate(expression) -> str:
    """One expression, or several (a list, or separated by new lines or semicolons)."""
    if isinstance(expression, (int, float)) and not isinstance(expression, bool):
        return f"{expression} = {_show(expression)}"
    parts = expression if isinstance(expression, (list, tuple)) else re.split(r"[;\n]+", str(expression or ""))
    parts = [str(p).strip() for p in parts if str(p).strip()][:40]
    if not parts:
        raise KitError("Give an expression, for example 1250 * 12 / 7.")
    lines = []
    for p in parts:
        try:
            lines.append(calculate_one(p))
        except KitError as e:
            if len(parts) == 1:
                raise
            lines.append(f"{p}: {e}")
    return "\n".join(lines)


# ---- dates -----------------------------------------------------------------------------------------

_MONTHS = {m: i for i, m in enumerate(["january", "february", "march", "april", "may", "june", "july", "august",
                                       "september", "october", "november", "december"], 1)}
_MONTHS.update({k[:3]: v for k, v in list(_MONTHS.items())})
_MONTHS["sept"] = 9
_DAYS = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"]


def parse_date(text, today: dt.date | None = None) -> dt.date:
    today = today or dt.date.today()
    raw = str(text or "").strip()
    s = re.sub(r"(?<=\d)(st|nd|rd|th)\b", "", raw.lower()).replace(",", " ")
    s = re.sub(r"\s+", " ", s).strip()
    if not s:
        raise KitError("A date is missing.")
    if s in ("today", "now"):
        return today
    if s == "tomorrow":
        return today + dt.timedelta(days=1)
    if s == "yesterday":
        return today - dt.timedelta(days=1)
    s = re.sub(r"[t ]\d{1,2}:\d{2}(:\d{2})?(\.\d+)?\s*(am|pm|z|[+-]\d{2}:?\d{2})?$", "", s).strip()   # a time of day is ignored
    for d in _DAYS:
        s = re.sub(rf"^{d.lower()}\s+|^{d.lower()[:3]}\s+", "", s)
    try:
        m = re.fullmatch(r"(\d{4})[-/.](\d{1,2})[-/.](\d{1,2})", s)
        if m:
            return dt.date(int(m.group(1)), int(m.group(2)), int(m.group(3)))
        m = re.fullmatch(r"(\d{1,2})[-/.](\d{1,2})[-/.](\d{2}|\d{4})", s)
        if m:
            a, b, y = int(m.group(1)), int(m.group(2)), int(m.group(3))
            y += 2000 if y < 70 else 1900 if y < 100 else 0
            if a > 12 and b <= 12:
                return dt.date(y, b, a)               # 25/12/2026 can only be day first
            return dt.date(y, a, b)                   # otherwise month first (US order)
        m = re.fullmatch(r"([a-z]+)\.? (\d{1,2})(?: (\d{4}))?", s)
        if m and m.group(1) in _MONTHS:
            return dt.date(int(m.group(3) or today.year), _MONTHS[m.group(1)], int(m.group(2)))
        m = re.fullmatch(r"(\d{1,2}) (?:of )?([a-z]+)\.?(?: (\d{4}))?", s)
        if m and m.group(2) in _MONTHS:
            return dt.date(int(m.group(3) or today.year), _MONTHS[m.group(2)], int(m.group(1)))
        m = re.fullmatch(r"([a-z]+)\.? (\d{4})", s)
        if m and m.group(1) in _MONTHS:
            return dt.date(int(m.group(2)), _MONTHS[m.group(1)], 1)
    except ValueError:
        raise KitError(f"'{raw}' is not a real date (check the day and month).")
    raise KitError(f"'{raw}' could not be read as a date. Write it as 2026-03-05, or March 5 2026.")


def _add_months(d: dt.date, months: int) -> dt.date:
    y, m = divmod(d.year * 12 + d.month - 1 + months, 12)
    if not 1 <= y <= 9999:
        raise KitError("That date is out of range.")
    last = [31, 29 if (y % 4 == 0 and (y % 100 != 0 or y % 400 == 0)) else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31][m]
    return dt.date(y, m + 1, min(d.day, last))


def _span(a: dt.date, b: dt.date) -> tuple[int, int, int]:
    """Whole years, months and days from a to b (a <= b)."""
    months = (b.year - a.year) * 12 + b.month - a.month
    if _add_months(a, months) > b:
        months -= 1
    rest = (b - _add_months(a, months)).days
    return months // 12, months % 12, rest


def _nice(d: dt.date) -> str:
    return f"{_DAYS[d.weekday()]}, {d.day} {d.strftime('%B')} {d.year} ({d.isoformat()})"


def _int(v, name) -> int:
    if v in (None, ""):
        return 0
    try:
        f = float(str(v).replace(",", "").strip())
    except ValueError:
        raise KitError(f"'{name}' must be a whole number.")
    if f != int(f) or abs(f) > 4_000_000:
        raise KitError(f"'{name}' must be a whole number of sensible size.")
    return int(f)


def date_calc(args: dict, today: dt.date | None = None) -> str:
    today = today or dt.date.today()
    a = {str(k).lower(): v for k, v in (args or {}).items()}
    action = str(a.get("action") or "").lower().strip()
    start = a.get("from") or a.get("start") or a.get("date") or a.get("date1")
    end = a.get("to") or a.get("end") or a.get("date2")
    shifts = {k: _int(a.get(k), k) for k in ("days", "weeks", "months", "years")}
    if not action:
        action = "between" if (start and end) else "add" if any(shifts.values()) else "weekday" if start else "today"
    action = {"diff": "between", "difference": "between", "until": "between", "since": "between", "age": "between",
              "subtract": "add", "plus": "add", "minus": "add", "day": "weekday", "dayofweek": "weekday",
              "day_of_week": "weekday", "now": "today", "info": "weekday"}.get(action, action)
    if action == "today":
        leap = today.year % 4 == 0 and (today.year % 100 != 0 or today.year % 400 == 0)
        return (f"Today is {_nice(today)}, week {today.isocalendar()[1]} of the year, "
                f"day {today.timetuple().tm_yday} of {366 if leap else 365}.")
    if action == "between":
        d1, d2 = parse_date(start or "today", today), parse_date(end or "today", today)
        lo, hi = min(d1, d2), max(d1, d2)
        days = (hi - lo).days
        y, m, d = _span(lo, hi)
        parts = [f"{n} {w}{'' if n == 1 else 's'}" for n, w in ((y, "year"), (m, "month"), (d, "day")) if n] or ["0 days"]
        full, extra = divmod(days, 7)
        work = full * 5 + sum(1 for i in range(extra) if (lo + dt.timedelta(days=full * 7 + i)).weekday() < 5)
        direction = "" if d1 <= d2 else " (the first date is the later one)"
        return (f"From {_nice(lo)} to {_nice(hi)}{direction}: {days:,} days. That is {', '.join(parts)}; "
                f"or {full:,} week{'' if full == 1 else 's'} and {extra} day{'' if extra == 1 else 's'}; {work:,} of those days are Monday to Friday (public holidays not removed). "
                "The count excludes the end date itself; add 1 to count both ends.")
    if action == "add":
        d0 = parse_date(start or "today", today)
        sign = -1 if str(a.get("action") or "").lower() in ("subtract", "minus") or a.get("direction") in ("back", "before", "ago") else 1
        try:
            d1 = _add_months(d0, sign * (shifts["months"] + 12 * shifts["years"])) + dt.timedelta(days=sign * (shifts["days"] + 7 * shifts["weeks"]))
        except OverflowError:
            raise KitError("That date is out of range.")
        if not any(shifts.values()):
            raise KitError("Say how much to add: days, weeks, months or years (a negative number goes back).")
        what = ", ".join(f"{'plus' if sign * n > 0 else 'minus'} {abs(n)} {k if abs(n) != 1 else k[:-1]}" for k, n in shifts.items() if n)
        return f"{_nice(d0)} {what} is {_nice(d1)}."
    if action == "weekday":
        d0 = parse_date(start or "today", today)
        delta = (d0 - today).days
        rel = "today" if delta == 0 else f"{delta:,} days from today" if delta > 0 else f"{-delta:,} days ago"
        return f"{_nice(d0)} is a {_DAYS[d0.weekday()]}, week {d0.isocalendar()[1]} of {d0.isocalendar()[0]}, {rel}."
    raise KitError("action must be one of: between (two dates), add (a date plus days/weeks/months/years), weekday, today.")


# ---- text ------------------------------------------------------------------------------------------

def _items(text: str) -> tuple[list[str], str]:
    """A list as people write it: one per line, or comma separated on one line."""
    s = str(text or "")
    lines = [ln.strip() for ln in s.replace("\r", "").split("\n") if ln.strip()]
    if len(lines) > 1:
        return [re.sub(r"^(?:[-*•]\s+|\d+[.)]\s+)", "", ln).strip() for ln in lines], "\n"
    if ";" in s:
        return [p.strip() for p in s.split(";") if p.strip()], "; "
    if "," in s:
        return [p.strip() for p in s.split(",") if p.strip()], ", "
    return ([p for p in s.split() if p], " ")


def _as_number(s: str):
    t = re.sub(r"[$€£¥,%\s]", "", s)
    try:
        return float(t)
    except ValueError:
        return None


def text_tool(args: dict) -> str:
    a = {str(k).lower(): v for k, v in (args or {}).items()}
    action = str(a.get("action") or "count").lower().strip()
    action = {"dedupe": "unique", "deduplicate": "unique", "distinct": "unique", "diff": "compare", "difference": "compare",
              "regex": "find", "search": "find", "match": "find", "extract": "find", "order": "sort", "alphabetize": "sort",
              "base64": "encode", "letters": "count", "words": "count", "length": "count", "reverse": "reverse",
              "checksum": "hash"}.get(action, action)
    text = a.get("text")
    if text is None:
        text = a.get("input") or a.get("content") or a.get("value") or a.get("a") or ""
    if isinstance(text, (list, tuple)):
        text = "\n".join(str(t) for t in text)
    text = str(text)
    if len(text) > 400_000:
        raise KitError("That text is too long for this tool (limit 400,000 characters).")
    if action == "count":
        find = a.get("find") or a.get("of") or a.get("letter") or a.get("word")
        words = re.findall(r"[^\W_]+(?:['’-][^\W_]+)*", text)
        lines = text.replace("\r", "").split("\n") if text else []
        bare = len(re.sub(r"\s", "", text))
        sentences = len(re.findall(r"[^.!?\s][^.!?]*[.!?]+|[^.!?\s][^.!?]*$", text.strip()))
        out = [f"Characters: {len(text):,} ({bare:,} without spaces). Letters: {sum(c.isalpha() for c in text):,}. "
               f"Digits: {sum(c.isdigit() for c in text):,}. Words: {len(words):,}. Lines: {len(lines):,}. "
               f"Sentences: {sentences:,}."]
        if find not in (None, ""):
            f = str(find)
            exact, loose = text.count(f), text.lower().count(f.lower())
            line = f"'{f}' appears {loose:,} time{'' if loose == 1 else 's'} ignoring capitals"
            if exact != loose:
                line += f" ({exact:,} with exactly that capitalisation)"
            if len(f) == 1 and loose and len(text) <= 200:
                spots = [str(i + 1) for i, c in enumerate(text) if c.lower() == f.lower()]
                line += f", at position{'' if len(spots) == 1 else 's'} {', '.join(spots)} of the text"
            elif len(f) > 1 and re.fullmatch(r"[\w'’-]+", f):
                whole = len(re.findall(rf"(?<![\w'’-]){re.escape(f)}(?![\w'’-])", text, flags=re.I))
                if whole != loose:
                    line += f"; {whole:,} of those as a whole word"
            out.append(line + ".")
        elif 0 < len(text) <= 60 and " " not in text.strip():
            tally = {}
            for c in text.lower():
                if c.isalpha():
                    tally[c] = tally.get(c, 0) + 1
            out.append("Letters in it: " + ", ".join(f"{c}={n}" for c, n in sorted(tally.items())) + ".")
        return " ".join(out)
    if action in ("sort", "unique", "reverse"):
        items, sep = _items(text)
        if not items:
            raise KitError("Give the list in 'text', one item per line or separated by commas.")
        note = ""
        if action == "unique" or a.get("unique"):
            seen, kept, dup = set(), [], {}
            for it in items:
                key = it.lower() if not a.get("case_sensitive") else it
                if key in seen:
                    dup[it] = dup.get(it, 1) + 1
                else:
                    seen.add(key)
                    kept.append(it)
            note = f"{len(items) - len(kept)} duplicate{'' if len(items) - len(kept) == 1 else 's'} removed, {len(kept)} left."
            if dup:
                note += " Repeated: " + ", ".join(f"{k} (x{n})" for k, n in list(dup.items())[:30]) + "."
            items = kept
        if action == "reverse":
            items = items[::-1]
        if action == "sort":
            by = str(a.get("by") or "").lower()
            nums = [_as_number(i) for i in items]
            if by == "length":
                items = sorted(items, key=lambda s: (len(s), s.lower()))
            elif all(n is not None for n in nums) and by != "text":
                items = [i for _, i in sorted(zip(nums, items), key=lambda p: p[0])]
                note += " Sorted as numbers."
            else:
                items = sorted(items, key=lambda s: (s.lower(), s))
            if a.get("descending") or str(a.get("order") or "").lower().startswith(("desc", "z", "high", "large", "rev")):
                items = items[::-1]
        return (note.strip() + "\n" if note.strip() else "") + f"{len(items)} items:\n" + sep.join(items)
    if action == "compare":
        other = a.get("text2")
        if other is None:
            other = a.get("b") or a.get("other") or a.get("second") or ""
        other = str(other)
        if len(other) > 400_000:
            raise KitError("The second text is too long for this tool.")
        if text == other:
            return "The two texts are identical, character for character."
        la, lb = text.replace("\r", "").split("\n"), other.replace("\r", "").split("\n")
        if len(la) == 1 and len(lb) == 1:
            wa, wb = text.split(), other.split()
            sm = difflib.SequenceMatcher(None, wa, wb, autojunk=False)
            ch = []
            for tag, i1, i2, j1, j2 in sm.get_opcodes():
                if tag == "replace":
                    ch.append(f"'{' '.join(wa[i1:i2])}' became '{' '.join(wb[j1:j2])}'")
                elif tag == "delete":
                    ch.append(f"removed '{' '.join(wa[i1:i2])}'")
                elif tag == "insert":
                    ch.append(f"added '{' '.join(wb[j1:j2])}'")
            if not ch:
                return "The two texts have the same words; they differ only in spacing."
            return f"{len(ch)} change{'' if len(ch) == 1 else 's'} (first text to second): " + "; ".join(ch[:60]) + "."
        diff = list(difflib.unified_diff(la, lb, "first", "second", lineterm="", n=1))
        added = sum(1 for d in diff if d.startswith("+") and not d.startswith("+++"))
        removed = sum(1 for d in diff if d.startswith("-") and not d.startswith("---"))
        ratio = difflib.SequenceMatcher(None, text, other, autojunk=len(text) + len(other) > 20000).ratio()
        body = "\n".join(diff[:400])
        if len(body) > 12000:
            body = body[:12000] + "\n... (cut short)"
        return (f"{removed} line{'' if removed == 1 else 's'} only in the first, {added} only in the second; "
                f"the texts are {ratio * 100:.0f}% alike. Lines starting - are from the first, + from the second:\n{body}")
    if action == "find":
        pat = a.get("pattern") or a.get("find") or a.get("regex")
        if not pat:
            raise KitError("Give the pattern (a regular expression) in 'pattern'.")
        try:
            rx = re.compile(str(pat), re.I if a.get("ignore_case") else 0)
        except re.error as e:
            raise KitError(f"That pattern is not a valid regular expression: {e}.")
        found = []
        for m in rx.finditer(text):
            found.append(m.group(0) if not m.groups() else " | ".join("" if g is None else g for g in m.groups()))
            if len(found) >= 300:
                break
        if not found:
            return "No match."
        return f"{len(found)}{'+' if len(found) >= 300 else ''} match{'' if len(found) == 1 else 'es'}:\n" + "\n".join(found)
    if action in ("encode", "decode"):
        how = str(a.get("how") or a.get("format") or a.get("encoding") or "base64").lower()
        try:
            if how in ("base64", "b64"):
                return (base64.b64encode(text.encode("utf-8")).decode("ascii") if action == "encode"
                        else base64.b64decode(text.strip() + "=" * (-len(text.strip()) % 4), validate=False).decode("utf-8", "replace"))
            if how in ("url", "percent", "uri"):
                return urllib.parse.quote(text, safe="") if action == "encode" else urllib.parse.unquote(text)
            if how == "hex":
                return text.encode("utf-8").hex() if action == "encode" else bytes.fromhex(re.sub(r"\s|0x", "", text)).decode("utf-8", "replace")
            if how in ("rot13",):
                import codecs
                return codecs.encode(text, "rot_13")
        except (ValueError, UnicodeError):
            raise KitError(f"That is not valid {how} text.")
        raise KitError("'how' must be base64, url, hex or rot13.")
    if action == "hash":
        how = str(a.get("how") or a.get("format") or "sha256").lower().replace("-", "")
        if how not in ("md5", "sha1", "sha256", "sha512"):
            raise KitError("'how' must be md5, sha1, sha256 or sha512.")
        return f"{how} of the text (as UTF-8): " + hashlib.new(how, text.encode("utf-8")).hexdigest()
    raise KitError("action must be one of: count, sort, unique, reverse, compare, find, encode, decode, hash.")


# ---- random ----------------------------------------------------------------------------------------

def random_tool(args: dict) -> str:
    a = {str(k).lower(): v for k, v in (args or {}).items()}
    action = str(a.get("action") or "").lower().strip()
    items = a.get("items") or a.get("choices") or a.get("options") or a.get("list")
    if isinstance(items, str):
        items = _items(items)[0]
    items = [str(i) for i in items] if isinstance(items, (list, tuple)) else []
    if not action:
        action = "pick" if items else "number"
    action = {"choose": "pick", "choice": "pick", "select": "pick", "roll": "dice", "die": "dice", "flip": "coin",
              "int": "number", "integer": "number", "guid": "uuid", "order": "shuffle"}.get(action, action)
    count = max(1, min(1000, _int(a.get("count") or a.get("n") or 1, "count")))
    rng = secrets.SystemRandom()
    if action == "pick":
        if not items:
            raise KitError("Give the things to pick from in 'items'.")
        if count == 1:
            return f"Picked at random from {len(items)}: {rng.choice(items)}"
        if a.get("repeats") or count > len(items):
            return f"Picked {count} at random (repeats allowed): " + ", ".join(rng.choice(items) for _ in range(count))
        return f"Picked {count} of {len(items)} at random, no repeats: " + ", ".join(rng.sample(items, count))
    if action == "shuffle":
        if not items:
            raise KitError("Give the things to shuffle in 'items'.")
        rng.shuffle(items)
        return "Shuffled at random:\n" + "\n".join(f"{i}. {t}" for i, t in enumerate(items, 1))
    if action == "number":
        lo, hi = _int(a.get("min") if a.get("min") is not None else a.get("from") or 1, "min"), _int(a.get("max") if a.get("max") is not None else a.get("to") or 100, "max")
        if lo > hi:
            lo, hi = hi, lo
        got = [rng.randint(lo, hi) for _ in range(count)]
        return f"Random whole number{'s' if count > 1 else ''} from {lo} to {hi}: " + ", ".join(str(g) for g in got)
    if action == "dice":
        spec = str(a.get("dice") or a.get("roll") or a.get("spec") or "1d6").lower().replace(" ", "")
        m = re.fullmatch(r"(\d*)d(\d+)([+-]\d+)?", spec)
        if not m:
            raise KitError("Write dice as 2d6, 1d20 or 3d8+2.")
        n, sides, mod = int(m.group(1) or 1), int(m.group(2)), int(m.group(3) or 0)
        if not (1 <= n <= 200 and 2 <= sides <= 100000):
            raise KitError("That is too many dice or sides.")
        rolls = [rng.randint(1, sides) for _ in range(n)]
        return f"Rolled {spec}: {', '.join(map(str, rolls))}" + (f" {m.group(3)}" if mod else "") + f" = {sum(rolls) + mod}"
    if action == "coin":
        flips = [rng.choice(["heads", "tails"]) for _ in range(count)]
        return "Coin: " + ", ".join(flips) + (f" ({flips.count('heads')} heads, {flips.count('tails')} tails)" if count > 1 else "")
    if action == "password":
        n = max(8, min(128, _int(a.get("length") or 20, "length")))
        sets = ["abcdefghijkmnopqrstuvwxyz", "ABCDEFGHJKLMNPQRSTUVWXYZ", "23456789"] + ([] if a.get("symbols") is False else ["!@#$%^&*-_=+?"])
        while True:
            pw = "".join(rng.choice("".join(sets)) for _ in range(n))
            if all(any(c in s for c in pw) for s in sets):
                return f"A random {n}-character password (made on this computer, shown only here): {pw}"
    if action == "uuid":
        return "\n".join(str(uuid.uuid4()) for _ in range(min(count, 50)))
    raise KitError("action must be one of: pick, shuffle, number, dice, coin, password, uuid.")


# ---- tables (CSV and Excel) ------------------------------------------------------------------------

MAX_TABLE_BYTES = 60 * 1024 * 1024
MAX_ROWS = 400_000


def _allowed_roots() -> list[Path]:
    roots = [Path.home()]
    try:
        from . import lab
        extra = lab.files_dir()
        if extra:
            roots.append(Path(extra))
    except Exception:
        pass
    return roots


def _checked_path(raw) -> Path:
    text = str(raw or "").strip().strip('"').strip("'")
    if not text or "\x00" in text or "://" in text:
        raise KitError("Give the full path of a .csv, .tsv or .xlsx file in the user's folder (find it with glob or ls first).")
    p = Path(text).expanduser()
    if not p.is_absolute():
        p = Path.home() / p
    try:
        real = p.resolve()
    except OSError:
        raise KitError("That path could not be opened.")
    ok = False
    for root in _allowed_roots():
        try:
            real.relative_to(root.resolve())
            ok = True
            break
        except (ValueError, OSError):
            continue
    if not ok:
        raise KitError("That file is outside the user's own folder, so it cannot be read.")
    if not real.is_file():
        raise KitError(f"There is no file at {real}. Find the exact path with glob or ls first.")
    if real.stat().st_size > MAX_TABLE_BYTES:
        raise KitError("That file is too large for this tool (limit 60 MB).")
    return real


def _cell(v) -> str:
    if v is None:
        return ""
    if isinstance(v, float) and v == int(v) and abs(v) < 1e15:
        return str(int(v))
    if isinstance(v, dt.datetime):
        return v.date().isoformat() if (v.hour, v.minute, v.second) == (0, 0, 0) else v.isoformat(sep=" ", timespec="seconds")
    return str(v).strip()


def _load_table(path: Path, sheet=None) -> tuple[list[str], list[list[str]], str]:
    ext = path.suffix.lower()
    note = ""
    if ext in (".xlsx", ".xlsm"):
        try:
            import openpyxl
        except ImportError:
            raise KitError("Excel files cannot be opened by this tool on this PC; use read_file on it instead.")
        try:
            wb = openpyxl.load_workbook(str(path), read_only=True, data_only=True)
        except Exception:
            raise KitError("That Excel file could not be opened (it may be damaged or password protected).")
        try:
            names = wb.sheetnames
            ws = None
            if sheet not in (None, ""):
                want = str(sheet).strip().lower()
                for n in names:
                    if n.lower() == want:
                        ws = wb[n]
                if ws is None and want.isdigit() and 1 <= int(want) <= len(names):
                    ws = wb[names[int(want) - 1]]
                if ws is None:
                    raise KitError(f"There is no sheet '{sheet}'. Sheets: {', '.join(names)}.")
            else:
                ws = wb[names[0]]
                if len(names) > 1:
                    note = f"Sheet '{ws.title}' was used; the file also has: {', '.join(n for n in names if n != ws.title)}. "
            rows = []
            for r in ws.iter_rows(values_only=True):
                rows.append([_cell(c) for c in r])
                if len(rows) > MAX_ROWS:
                    break
        finally:
            wb.close()
    elif ext in (".csv", ".tsv", ".txt", ".tab"):
        data = path.read_bytes()
        for enc in ("utf-8-sig", "utf-16", "cp1252"):
            try:
                text = data.decode(enc)
                break
            except UnicodeError:
                continue
        else:
            text = data.decode("latin-1")
        sample = text[:20000]
        delim = "\t" if ext in (".tsv", ".tab") else None
        if delim is None:
            first = sample.split("\n", 1)[0]
            delim = max([",", ";", "\t", "|"], key=lambda d: first.count(d))
            if first.count(delim) == 0:
                delim = ","
        rows = []
        for r in csv.reader(io.StringIO(text), delimiter=delim):
            rows.append([c.strip() for c in r])
            if len(rows) > MAX_ROWS:
                break
    else:
        raise KitError("This tool reads .csv, .tsv and .xlsx files. For other files use read_file.")
    while rows and not any(rows[-1]):
        rows.pop()
    while rows and not any(rows[0]):          # blank lines above the header
        rows.pop(0)
    if not rows:
        raise KitError("That file has no rows.")
    # the header: the first row whose cells are mostly filled and mostly not numbers
    head_at = 0
    width = max(len(r) for r in rows[:50])
    for i, r in enumerate(rows[:15]):
        filled = [c for c in r if c]
        if len(filled) >= max(2, int(width * 0.6)) and sum(_as_number(c) is None for c in filled) >= len(filled) * 0.7:
            head_at = i
            break
    if head_at:
        note += f"The first {head_at} line{'' if head_at == 1 else 's'} above the header row were skipped. "
    header = [c or f"column {i + 1}" for i, c in enumerate(rows[head_at] + [""] * (width - len(rows[head_at])))]
    seen = {}
    for i, h in enumerate(header):
        seen[h.lower()] = seen.get(h.lower(), 0) + 1
        if seen[h.lower()] > 1:
            header[i] = f"{h} ({seen[h.lower()]})"
    body = [r + [""] * (width - len(r)) for r in rows[head_at + 1:] if any(r)]
    if len(rows) > MAX_ROWS:
        note += f"Only the first {MAX_ROWS:,} rows were read. "
    return header, body, note


def _money(s: str):
    """A cell as a number: $1,250.50, (300), 12%, 1.250,50 and plain numbers. None when it is not one."""
    t = str(s).strip()
    if not t:
        return None
    neg = t.startswith("(") and t.endswith(")")
    t = re.sub(r"[$€£¥\s]|USD|EUR|GBP", "", t.strip("()"))
    t = t.rstrip("%")
    if re.fullmatch(r"-?\d{1,3}(\.\d{3})+(,\d+)?", t):         # 1.250,50
        t = t.replace(".", "").replace(",", ".")
    elif re.fullmatch(r"-?\d+,\d{1,2}", t):                     # 12,5
        t = t.replace(",", ".")
    else:
        t = t.replace(",", "")
    try:
        v = float(t)
    except ValueError:
        return None
    if math.isnan(v) or math.isinf(v):
        return None
    return -v if neg else v


def _col(header: list[str], name) -> int:
    if name in (None, ""):
        raise KitError("Say which column. Columns: " + ", ".join(header) + ".")
    want = str(name).strip().lower()
    for i, h in enumerate(header):
        if h.lower() == want:
            return i
    if re.fullmatch(r"[a-z]{1,2}", want) and want.upper() == str(name).strip():      # a spreadsheet letter: B, AC
        n = 0
        for ch in want:
            n = n * 26 + ord(ch) - 96
        if 1 <= n <= len(header):
            return n - 1
    if want.isdigit() and 1 <= int(want) <= len(header):
        return int(want) - 1
    near = [i for i, h in enumerate(header) if want in h.lower() or h.lower() in want]
    if len(near) == 1:
        return near[0]
    close = difflib.get_close_matches(want, [h.lower() for h in header], n=1, cutoff=0.75)
    if close:
        return [h.lower() for h in header].index(close[0])
    raise KitError(f"There is no column '{name}'. Columns: " + ", ".join(header) + ".")


def _column_value(header: list[str], name):
    """A column, or a formula over columns such as "units * unit_price". Returns (label, row -> number or None,
    row -> cell text)."""
    text = str(name).strip()
    exact = [k for k, h in enumerate(header) if h.lower() == text.lower()]
    if exact or not re.search(r"[*/+]|\s-\s", text):
        i = exact[0] if exact else _col(header, text)
        return header[i], (lambda r: _money(r[i])), (lambda r: r[i])
    expr, used = text, []
    for i in sorted(range(len(header)), key=lambda k: -len(header[k])):
        pat = re.compile(r"(?<![\w.])" + re.escape(header[i]) + r"(?![\w.])", re.I)
        if pat.search(expr):
            expr = pat.sub(f"v{len(used)}_", expr)
            used.append(i)
    if not used:
        raise KitError(f"'{text}' names no column. Columns: " + ", ".join(header) + ".")
    try:
        tree = ast.parse(_prepare(expr), mode="eval")
    except SyntaxError:
        raise KitError(f"The column formula '{text}' could not be read. Write it like: units * unit_price.")

    def value(r):
        vals = [_money(r[i]) for i in used]
        if any(v is None for v in vals):
            return None
        _ENV.clear()
        _ENV.update({f"v{k}_": v for k, v in enumerate(vals)})
        try:
            out = _eval(tree)
            return float(out) if not isinstance(out, (list, bool)) else None
        except (KitError, OverflowError, ZeroDivisionError):
            return None
        finally:
            _ENV.clear()
    return text, value, (lambda r: "" if any(r[i] == "" for i in used) else "x")


_OPS = [(">=", lambda a, b: a >= b), ("<=", lambda a, b: a <= b), ("!=", lambda a, b: a != b), ("<>", lambda a, b: a != b),
        ("==", lambda a, b: a == b), ("=", lambda a, b: a == b), (">", lambda a, b: a > b), ("<", lambda a, b: a < b)]


def _condition(header, cond):
    """One filter as (column index, test on the cell text)."""
    if isinstance(cond, dict):
        c = {str(k).lower(): v for k, v in cond.items()}
        col, op, val = c.get("column") or c.get("col") or c.get("field"), str(c.get("op") or c.get("operator") or "=").lower().strip(), c.get("value")
    else:
        text = str(cond).strip()
        m = re.match(r"^(.+?)\s+(not contains|contains|starts with|ends with|is not|is|equals)\s+(.*)$", text, re.I)
        if m:
            col, op, val = m.group(1), m.group(2).lower(), m.group(3)
        else:
            for sym, _ in _OPS:
                if sym in text:
                    col, val = text.split(sym, 1)
                    op = sym
                    break
            else:
                raise KitError(f"The filter '{text}' could not be read. Write it like: Category = Food, Amount > 100, Name contains smith.")
    idx = _col(header, str(col).strip())
    val = "" if val is None else str(val).strip().strip('"').strip("'")
    op = {"is": "=", "equals": "=", "eq": "=", "is not": "!=", "ne": "!=", "gt": ">", "lt": "<", "gte": ">=", "ge": ">=", "lte": "<=", "le": "<=",
          "contain": "contains", "includes": "contains", "has": "contains", "startswith": "starts with", "endswith": "ends with"}.get(op, op)
    num = _money(val)
    if op == "contains":
        return idx, lambda c: val.lower() in c.lower()
    if op == "not contains":
        return idx, lambda c: val.lower() not in c.lower()
    if op == "starts with":
        return idx, lambda c: c.lower().startswith(val.lower())
    if op == "ends with":
        return idx, lambda c: c.lower().endswith(val.lower())
    for sym, fn in _OPS:
        if op == sym:
            def test(c, fn=fn, sym=sym):
                n = _money(c)
                if num is not None and n is not None:
                    return fn(n, num)
                if sym in ("=", "==", "!=", "<>"):
                    return fn(c.strip().lower(), val.lower())
                return fn(c.strip().lower(), val.lower()) if c.strip() else False        # dates as text (2026-03-05) compare correctly
            return idx, test
    raise KitError(f"The filter operator '{op}' is not known. Use = != > >= < <= contains, starts with, ends with.")


def _stat(values: list[float], stat: str):
    if stat == "count":
        return len(values)
    if not values:
        return None
    if stat == "sum":
        return math.fsum(values)
    if stat == "average":
        return math.fsum(values) / len(values)
    if stat == "min":
        return min(values)
    if stat == "max":
        return max(values)
    if stat == "median":
        return statistics.median(values)
    raise KitError("stat must be sum, average, min, max, median, count or distinct.")


def _n(v) -> str:
    if v is None:
        return "no numbers"
    if isinstance(v, float):
        v = round(v, 6)
        if v == int(v):
            v = int(v)
    return _show(v) if not isinstance(v, float) else f"{v:,.6f}".rstrip("0").rstrip(".")


def table(args: dict) -> str:
    a = {str(k).lower(): v for k, v in (args or {}).items()}
    path = _checked_path(a.get("path") or a.get("file") or a.get("filename"))
    header, rows, note = _load_table(path, a.get("sheet"))
    action = str(a.get("action") or "").lower().strip()
    stat = str(a.get("stat") or a.get("function") or a.get("aggregate") or "").lower().strip()
    stat = {"total": "sum", "avg": "average", "mean": "average", "minimum": "min", "maximum": "max", "unique": "distinct",
            "counts": "count", "number": "count"}.get(stat, stat)
    if action in ("sum", "total", "average", "avg", "mean", "min", "max", "median", "count", "distinct", "unique"):
        stat, action = {"total": "sum", "avg": "average", "mean": "average", "unique": "distinct"}.get(action, action), "calculate"
    if not action:
        action = "calculate" if stat or a.get("group_by") else "describe"
    action = {"aggregate": "calculate", "compute": "calculate", "stats": "calculate", "show": "rows", "list": "rows", "filter": "rows",
              "top": "rows", "head": "rows", "info": "describe", "columns": "describe", "summary": "describe"}.get(action, action)
    where = a.get("where") or a.get("filter") or a.get("filters") or []
    if isinstance(where, (str, dict)):
        where = [w for w in re.split(r"\s+(?:and|AND|&&)\s+", where)] if isinstance(where, str) else [where]
    tests = [_condition(header, w) for w in where if w not in (None, "")]
    total_rows = len(rows)
    if tests:
        rows = [r for r in rows if all(t(r[i]) for i, t in tests)]
    kept = f"{len(rows):,} of {total_rows:,} rows match the filter. " if tests else ""
    name = path.name
    if action == "describe":
        out = [f"{note}{name}: {total_rows:,} rows, {len(header)} columns. {kept}"]
        for i, h in enumerate(header):
            cells = [r[i] for r in rows if r[i] != ""]
            nums = [v for v in (_money(c) for c in cells) if v is not None]
            if cells and len(nums) >= 0.8 * len(cells):
                out.append(f"- {h}: numbers, {len(nums):,} filled; sum {_n(math.fsum(nums))}, average {_n(math.fsum(nums) / len(nums))}, "
                           f"min {_n(min(nums))}, max {_n(max(nums))}")
            else:
                distinct = list(dict.fromkeys(cells))
                shown = ", ".join(distinct[:8]) + (", ..." if len(distinct) > 8 else "")
                out.append(f"- {h}: text, {len(cells):,} filled, {len(distinct):,} different values" + (f" ({shown})" if distinct and len(shown) < 300 else ""))
        out.append("First rows:")
        out.append(" | ".join(header))
        for r in rows[:5]:
            out.append(" | ".join(c[:40] for c in r))
        return "\n".join(out)
    if action == "calculate":
        stat = stat or "sum"
        col = a.get("column") or a.get("columns") or a.get("col") or a.get("field")
        if isinstance(col, (list, tuple)):
            col = col[0] if col else None
        by = a.get("group_by") or a.get("by") or a.get("group")
        if stat in ("count", "distinct") and col in (None, "") and not by:
            return f"{note}{kept}{name}: {len(rows):,} rows" + (" match." if tests else " in total.")
        ci = None
        if col not in (None, ""):
            ci, number_of, text_of = _column_value(header, col)
        if ci is None and stat not in ("count",):
            raise KitError("Say which column to work on. Columns: " + ", ".join(header) + ".")

        def work(rs):
            if stat == "distinct":
                vals = list(dict.fromkeys(text_of(r) for r in rs if text_of(r) != ""))
                return f"{len(vals):,} different values" + (": " + ", ".join(vals[:60]) + (", ..." if len(vals) > 60 else "") if len(vals) <= 200 else "")
            if stat == "count":
                return _n(len(rs) if ci is None else sum(1 for r in rs if text_of(r) != ""))
            nums, skipped = [], 0
            for r in rs:
                if text_of(r) == "":
                    continue
                v = number_of(r)
                if v is None:
                    skipped += 1
                else:
                    nums.append(v)
            out = _n(_stat(nums, stat))
            if skipped:
                out += f" ({skipped} cell{'' if skipped == 1 else 's'} that are not numbers were left out)"
            return out + (f" over {len(nums):,} numbers" if stat != "count" and not skipped and len(nums) != len(rs) else "")
        label = f"{stat} of {ci}" if ci is not None else "count of rows"
        if by not in (None, ""):
            bi = _col(header, by)
            groups: dict = {}
            for r in rows:
                groups.setdefault(r[bi] or "(blank)", []).append(r)
            lines = []
            for g, rs in groups.items():
                lines.append((g, work(rs), rs))
            def sort_key(item):
                v = _money(item[1].split(" ")[0])
                return (0, -v) if v is not None else (1, 0)
            lines.sort(key=sort_key)
            limit = max(1, min(200, _int(a.get("limit") or 60, "limit")))
            body = "\n".join(f"- {g}: {v}" for g, v, _ in lines[:limit])
            more = f"\n... and {len(lines) - limit} more groups" if len(lines) > limit else ""
            overall = work(rows) if stat in ("sum", "count") else ""
            return (f"{note}{kept}{name}: {label} for each {header[bi]} ({len(lines)} groups, largest first):\n{body}{more}"
                    + (f"\nAll together: {overall}" if overall else ""))
        return f"{note}{kept}{name}: {label} = {work(rows)}"
    if action == "rows":
        sort_by = a.get("sort_by") or a.get("sort") or a.get("order_by")
        if sort_by not in (None, ""):
            si = _col(header, sort_by)
            nums = [_money(r[si]) for r in rows]
            desc = bool(a.get("descending")) or str(a.get("order") or "").lower().startswith(("desc", "high", "large", "z"))
            if sum(n is not None for n in nums) >= 0.8 * max(1, len(rows)):
                rows = [r for _, r in sorted(zip(nums, rows), key=lambda p: (p[0] is None, p[0] if p[0] is not None else 0), reverse=desc)]
                if desc:        # blanks last either way
                    rows = [r for r in rows if _money(r[si]) is not None] + [r for r in rows if _money(r[si]) is None]
            else:
                rows = sorted(rows, key=lambda r: r[si].lower(), reverse=desc)
        cols = a.get("columns") or a.get("column")
        idxs = list(range(len(header)))
        if cols not in (None, "", []):
            cols = cols if isinstance(cols, (list, tuple)) else [c for c in re.split(r"\s*,\s*", str(cols)) if c]
            idxs = [_col(header, c) for c in cols]
        limit = max(1, min(200, _int(a.get("limit") or 20, "limit")))
        out = [f"{note}{kept}{name}: showing {min(limit, len(rows)):,} of {len(rows):,} rows" + (f", sorted by {header[si]}" if sort_by not in (None, "") else "") + ".",
               " | ".join(header[i] for i in idxs)]
        for r in rows[:limit]:
            out.append(" | ".join(r[i][:80] for i in idxs))
        return "\n".join(out)
    raise KitError("action must be one of: describe (what is in the file), calculate (sum, average, min, max, median, count, "
                   "distinct of a column, optionally group_by another), rows (show rows, optionally filtered and sorted).")
