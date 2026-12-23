#!/usr/bin/env python3
"""MusicBridge Argos Translate 常驻侧车：逐行 JSON 请求/响应，缓存已加载语言模型。"""
import json
import sys

try:
    import argostranslate.translate as argos_translate
    ARGOS_IMPORT_ERROR = None
except Exception as exc:  # pragma: no cover - 取决于本地安装
    argos_translate = None
    ARGOS_IMPORT_ERROR = exc.__class__.__name__

_translations = {}


def get_translation(source, target):
    key = (source, target)
    if key in _translations:
        return _translations[key]
    languages = argos_translate.get_installed_languages()
    from_lang = next((lang for lang in languages if lang.code == source), None)
    to_lang = next((lang for lang in languages if lang.code == target), None)
    if from_lang is None or to_lang is None:
        _translations[key] = None
        return None
    try:
        translation = from_lang.get_translation(to_lang)
    except Exception:
        translation = None
    _translations[key] = translation
    return translation


def handle(request):
    op = request.get("op")
    if argos_translate is None:
        if op == "status":
            return {"ok": True, "available": False, "reason": "ARGOS_NOT_INSTALLED",
                    "detail": ARGOS_IMPORT_ERROR or "argostranslate 未安装"}
        return {"ok": False, "error": "ARGOS_NOT_INSTALLED", "detail": "argostranslate 未安装"}
    source = str(request.get("source") or "")
    target = str(request.get("target") or "")
    translation = get_translation(source, target)
    if op == "status":
        if translation is None:
            return {"ok": True, "available": False, "reason": "MODEL_MISSING",
                    "detail": "缺少语言模型 {}->{}".format(source, target)}
        return {"ok": True, "available": True, "reason": None, "detail": "ok"}
    if op == "translate":
        if translation is None:
            return {"ok": False, "error": "MODEL_MISSING",
                    "detail": "缺少语言模型 {}->{}".format(source, target)}
        results = []
        for line in request.get("lines") or []:
            try:
                results.append(translation.translate(str(line)) or "")
            except Exception:
                results.append("")
        return {"ok": True, "translations": results}
    return {"ok": False, "error": "UNSUPPORTED_OPERATION", "detail": "unknown op"}


def main():
    for raw in sys.stdin:
        raw = raw.strip()
        if not raw:
            continue
        try:
            request = json.loads(raw)
            response = handle(request)
        except Exception as exc:  # pragma: no cover
            response = {"ok": False, "error": "INTERNAL_ERROR", "detail": exc.__class__.__name__}
        sys.stdout.write(json.dumps(response, ensure_ascii=False) + "\n")
        sys.stdout.flush()


if __name__ == "__main__":
    main()
