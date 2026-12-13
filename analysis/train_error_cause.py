"""训练一个小的 LightGBM 错因分类器，并用 SHAP 计算特征贡献。

标签是规则诊断已经给出的错因，只用答错记录。模型只做离线分析，
不参与听写判分。真实错题不足时改用标明的模拟数据。

用法（在仓库根目录）：
    python analysis/train_error_cause.py
    python analysis/train_error_cause.py --source real
    python analysis/train_error_cause.py --source synthetic
"""

from __future__ import annotations

import argparse
import json
import sys
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from diagnosis import self_check  # noqa: E402
from features import FEATURE_LABELS, FEATURE_NAMES, vectorize  # noqa: E402
from real_data import RealLoad, load_real  # noqa: E402
from records import CAUSES, CAUSE_LABELS, KNOWLEDGE_LABELS, Sample  # noqa: E402
from synthetic import generate  # noqa: E402

DEFAULT_OUT = ROOT / "error-cause-model.json"
MIN_REAL = 60
MIN_PER_CLASS = 12


def main() -> None:
    self_check()
    args = _args()
    real = load_real()
    source, samples, note = _choose(args, real)
    payload = _train(samples, source, note, len(real.samples), args)
    _write(args.out, payload)
    _print_summary(payload, args.out)


def _args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="用 LightGBM 和 SHAP 分析规则错因")
    parser.add_argument("--source", choices=("auto", "synthetic", "real"), default="auto")
    parser.add_argument("--out", type=Path, default=DEFAULT_OUT)
    parser.add_argument("--per-class", type=int, default=200)
    parser.add_argument("--min-real", type=int, default=MIN_REAL)
    parser.add_argument("--min-per-class", type=int, default=MIN_PER_CLASS)
    parser.add_argument("--seed", type=int, default=42)
    return parser.parse_args()


def _choose(args: argparse.Namespace, real: RealLoad) -> tuple[str, list[Sample], str]:
    counts = Counter(sample.error_cause for sample in real.samples)
    enough = (
        real.error is None
        and len(real.samples) >= args.min_real
        and all(counts[cause] >= args.min_per_class for cause in CAUSES)
    )
    detail = _real_detail(real, counts, args)
    if args.source == "real":
        if real.error:
            raise SystemExit(f"无法用真实数据训练：{real.error}")
        if not enough:
            raise SystemExit(f"真实错题不足，未改写结果文件。{detail}")
        return "real", real.samples, detail
    if args.source == "synthetic" or not enough:
        rng = np.random.default_rng(args.seed)
        samples = generate(rng, per_class=args.per_class)
        if not all(sample.synthetic for sample in samples):
            raise SystemExit("模拟样本必须标明 synthetic")
        return "synthetic", samples, detail
    return "real", real.samples, detail


def _real_detail(real: RealLoad, counts: Counter, args: argparse.Namespace) -> str:
    if real.error:
        return f"{real.error}本次不会把模拟结果说成真实听写。"
    parts = [f"{CAUSE_LABELS[cause]} {counts[cause]}" for cause in CAUSES]
    return (
        f"作答库里带规则错因的错题共 {len(real.samples)} 条（{'，'.join(parts)}）。"
        f"单独用真实数据训练需要至少 {args.min_real} 条，且每种错因不少于 {args.min_per_class} 条。"
    )


def _train(samples: list[Sample], source: str, note: str, real_count: int, args: argparse.Namespace) -> dict:
    import lightgbm as lgb
    import shap
    from sklearn.metrics import accuracy_score, f1_score, precision_recall_fscore_support
    from sklearn.model_selection import train_test_split

    labels = [sample.error_cause for sample in samples]
    if any(label not in CAUSES for label in labels):
        raise SystemExit("标签必须是三种规则错因")
    if any(name in ("error_cause", "error_rule") for name in FEATURE_NAMES):
        raise SystemExit("特征不能包含错因标签")
    matrix = np.asarray([vectorize(sample) for sample in samples], dtype=np.float64)
    if matrix.shape[1] != len(FEATURE_NAMES) or not np.isfinite(matrix).all():
        raise SystemExit("特征矩阵无效")
    target = np.asarray(labels)
    train_x, test_x, train_y, test_y = train_test_split(
        matrix, target, test_size=0.25, random_state=args.seed, stratify=target
    )
    model = lgb.LGBMClassifier(
        objective="multiclass",
        n_estimators=80,
        learning_rate=0.08,
        num_leaves=15,
        min_child_samples=8,
        subsample=0.9,
        subsample_freq=1,
        colsample_bytree=0.9,
        random_state=args.seed,
        verbosity=-1,
        n_jobs=1,
    )
    model.fit(train_x, train_y)
    test_pred = model.predict(test_x)
    train_pred = model.predict(train_x)
    precision, recall, f1, support = precision_recall_fscore_support(
        test_y, test_pred, labels=list(CAUSES), average=None, zero_division=0
    )
    shap_rows = _shap_rows(shap, model, test_x)
    class_counts = Counter(labels)
    knowledge_counts = Counter(sample.knowledge for sample in samples)
    synthetic = source == "synthetic"
    disclaimer = _disclaimer(synthetic)
    return {
        "available": True,
        "dataSource": source,
        "dataSourceLabel": "模拟/合成" if synthetic else "真实作答",
        "sampleCount": len(samples),
        "realSampleCount": real_count,
        "realDataSufficient": (not synthetic) and real_count >= args.min_real,
        "minRealSamples": args.min_real,
        "minPerClass": args.min_per_class,
        "trainCount": int(len(train_y)),
        "testCount": int(len(test_y)),
        "trainedAt": datetime.now(timezone.utc).replace(microsecond=0).isoformat(),
        "model": "LightGBM",
        "explainer": "SHAP TreeExplainer",
        "labelSource": "规则诊断 ErrorDiagnosis 给出的错因（只用答错记录）",
        "disclaimer": disclaimer,
        "note": note
        + "特征来自知识点、拼写差异和过程数据（重听、停顿、用时、识别原文），不含 error_cause 或 error_rule。"
        + "同一错因会搭配不同的过程信号，模型拟合的是规则标签，不是另一套线上诊断。",
        "seed": args.seed,
        "classes": [
            {"code": cause, "label": CAUSE_LABELS[cause], "count": int(class_counts[cause])}
            for cause in CAUSES
        ],
        "knowledge": [
            {"code": code, "label": KNOWLEDGE_LABELS.get(code, code), "count": int(count)}
            for code, count in sorted(knowledge_counts.items())
        ],
        "metrics": {
            "accuracy": _round(accuracy_score(test_y, test_pred)),
            "macroF1": _round(f1_score(test_y, test_pred, average="macro", labels=list(CAUSES))),
            "trainAccuracy": _round(accuracy_score(train_y, train_pred)),
            "majorityBaseline": _round(max(Counter(test_y).values()) / len(test_y)),
            "perClass": [
                {
                    "code": cause,
                    "label": CAUSE_LABELS[cause],
                    "precision": _round(precision[index]),
                    "recall": _round(recall[index]),
                    "f1": _round(f1[index]),
                    "support": int(support[index]),
                }
                for index, cause in enumerate(CAUSES)
            ],
        },
        "shap": shap_rows,
        "libraries": {"lightgbm": lgb.__version__, "shap": shap.__version__},
    }


def _shap_rows(shap_module, model, test_x: np.ndarray) -> list[dict]:
    values, classes = _shap_values(shap_module, model, test_x)
    if values.shape[1] != len(FEATURE_NAMES) or values.shape[2] != len(classes):
        raise SystemExit(f"SHAP 形状异常：{values.shape}")
    overall = np.mean(np.abs(values), axis=(0, 2))
    by_class = np.mean(np.abs(values), axis=0)
    rows = []
    for index, name in enumerate(FEATURE_NAMES):
        rows.append(
            {
                "name": name,
                "label": FEATURE_LABELS[name],
                "meanAbsShap": round(float(overall[index]), 6),
                "byClass": {
                    str(cause): round(float(by_class[index, class_index]), 6)
                    for class_index, cause in enumerate(classes)
                },
            }
        )
    rows.sort(key=lambda row: (-row["meanAbsShap"], row["name"]))
    return rows


def _shap_values(shap_module, model, test_x: np.ndarray) -> tuple[np.ndarray, list[str]]:
    classes = [str(cause) for cause in model.classes_]
    try:
        explainer = shap_module.TreeExplainer(model)
        raw = _call_shap(explainer, test_x)
    except Exception:
        explainer = shap_module.TreeExplainer(model.booster_)
        raw = _call_shap(explainer, test_x)
    values = _normalize_shap(raw, len(test_x), len(FEATURE_NAMES), len(classes))
    return values, classes


def _call_shap(explainer, test_x: np.ndarray):
    try:
        return explainer.shap_values(test_x, check_additivity=False)
    except TypeError:
        return explainer.shap_values(test_x)


def _normalize_shap(raw, n_samples: int, n_features: int, n_classes: int) -> np.ndarray:
    if isinstance(raw, list):
        arrays = [np.asarray(item) for item in raw]
        if len(arrays) == n_classes and arrays[0].shape == (n_samples, n_features):
            return np.stack(arrays, axis=-1)
        if len(arrays) == n_classes and arrays[0].shape == (n_samples, n_features + 1):
            return np.stack([item[:, :n_features] for item in arrays], axis=-1)
    values = np.asarray(raw)
    if values.ndim == 3 and values.shape == (n_classes, n_samples, n_features):
        return np.transpose(values, (1, 2, 0))
    if values.ndim == 3 and values.shape == (n_classes, n_samples, n_features + 1):
        return np.transpose(values[:, :, :n_features], (1, 2, 0))
    if values.ndim == 3 and values.shape[:2] == (n_samples, n_features) and values.shape[2] == n_classes:
        return values
    if values.ndim == 3 and values.shape[1] == n_features + 1 and values.shape[2] == n_classes:
        return values[:, :n_features, :]
    if values.ndim == 3 and values.shape == (n_samples, n_classes, n_features):
        return np.transpose(values, (0, 2, 1))
    raise SystemExit(f"无法识别 SHAP 输出：type={type(raw).__name__} shape={getattr(values, 'shape', None)}")


def _disclaimer(synthetic: bool) -> str:
    shared = "标签是现行规则诊断给出的错因。模型只做离线分析，不参与听写判分，也不替换线上错因、补练和设备绑定。"
    if synthetic:
        return (
            "本次用模拟/合成的错题训练。"
            + shared
            + "模拟数据上的准确率不能当成申报书里的 70% 或 80%。"
        )
    return shared + "这里的准确率是相对规则标签的拟合程度，不能当成申报书里的 70% 或 80%。"


def _round(value: float) -> float:
    number = float(value)
    if not np.isfinite(number):
        raise SystemExit("模型指标不是有限数值")
    return round(number, 4)


def _write(path: Path, payload: dict) -> None:
    if "达标" in payload["disclaimer"]:
        raise SystemExit("说明文字不能把结果写成达标")
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_suffix(path.suffix + ".tmp")
    temporary.write_text(json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    temporary.replace(path)


def _print_summary(payload: dict, path: Path) -> None:
    metrics = payload["metrics"]
    top = "、".join(row["label"] for row in payload["shap"][:3])
    print(f"数据来源：{payload['dataSourceLabel']}（{payload['dataSource']}）")
    print(f"样本：{payload['sampleCount']}，其中真实错题 {payload['realSampleCount']}")
    print(f"测试集拟合准确率：{metrics['accuracy']}，宏平均 F1：{metrics['macroF1']}，多数类基线：{metrics['majorityBaseline']}")
    print(f"训练集拟合准确率：{metrics['trainAccuracy']}")
    print(f"SHAP 前三：{top}")
    print(f"结果已写入 {path}")
    print(payload["disclaimer"])


if __name__ == "__main__":
    main()
