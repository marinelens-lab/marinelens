import copy
import pytest
from algorithm.adapters import CLASSES
from algorithm.evaluation import evaluate_coco, fixed_pr


def fixture():
    gt = {
        "images": [{"id": 1, "file_name": "fixture.png", "width": 200, "height": 200}],
        "categories": [{"id": i + 1, "name": name} for i, name in enumerate(CLASSES)],
        "annotations": [
            {
                "id": i + 1,
                "image_id": 1,
                "category_id": i + 1,
                "bbox": [i * 10, 0, 8, 8],
                "area": 64,
                "iscrowd": 0,
            }
            for i in range(10)
        ],
    }
    pred = [
        {
            "image_id": 1,
            "category_id": a["category_id"],
            "bbox": a["bbox"],
            "score": 0.9,
        }
        for a in gt["annotations"]
    ]
    return gt, pred


def test_perfect_ten_class_coco():
    gt, pred = fixture()
    metrics, counts = evaluate_coco(gt, pred)
    assert metrics["map50_95"] == pytest.approx(1)
    assert metrics["map50"] == pytest.approx(1)
    assert all(v == pytest.approx(1) for v in metrics["per_class_ap"].values())
    assert metrics["precision"] == metrics["recall"] == 1
    assert counts == {"tp": 10, "fp": 0, "fn": 0}


def test_working_point_separate_from_ap():
    gt, pred = fixture()
    pred[0]["score"] = 0.1
    metrics, counts = evaluate_coco(gt, pred)
    assert metrics["map50_95"] == pytest.approx(1)
    assert metrics["recall"] == 0.9 and counts["fn"] == 1


def test_duplicate_prediction_one_to_one():
    gt, pred = fixture()
    pred.append(copy.deepcopy(pred[0]))
    result = fixed_pr(gt, pred)
    assert result["tp"] == 10 and result["fp"] == 1
    assert result["precision"] == pytest.approx(10 / 11)


def test_empty_predictions_and_missing_class():
    gt, _ = fixture()
    gt["annotations"] = gt["annotations"][:1]
    m, _ = evaluate_coco(gt, [])
    assert m["map50_95"] == 0 and m["precision"] is None and m["recall"] == 0
    assert m["per_class_ap"]["1"] is None and "ap_1" in m["missing_reasons"]


def test_wrong_class_does_not_match():
    gt, pred = fixture()
    pred[0]["category_id"] = 2
    result = fixed_pr(gt, pred)
    assert result["tp"] == 9 and result["fp"] == 1 and result["fn"] == 1


def test_crowd_rejected():
    gt, pred = fixture()
    gt["annotations"][0]["iscrowd"] = 1
    with pytest.raises(ValueError):
        fixed_pr(gt, pred)
