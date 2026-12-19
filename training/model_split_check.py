"""Model split check (owner, Dec 19): the Digit Reader that ships is the one the photo tests score, and it never trained on
the held-out photo-exam packages.

  python3 -I training/model_split_check.py [models dir]

Once models/TRAINING.json says digit_classifier.exam_packages_excluded, digit_classifier.lrw and digit_classifier_exam.lrw
must be the same file byte for byte (the photo tests read the second one). Before that (the Dec 18 pair: the shipped model
trained on the exam packages, its twin did not) both files must exist. Exit 1 on a problem; run by train_all.sh and tools/prepush.sh.
"""
import hashlib, json, os, sys


def problem(models):
    a, b = os.path.join(models, "digit_classifier.lrw"), os.path.join(models, "digit_classifier_exam.lrw")
    if not os.path.exists(a) or not os.path.exists(b):
        return "digit_classifier.lrw or digit_classifier_exam.lrw is missing"
    t = os.path.join(models, "TRAINING.json")
    meta = json.load(open(t)).get("digit_classifier", {}) if os.path.exists(t) else {}
    same = hashlib.sha256(open(a, "rb").read()).digest() == hashlib.sha256(open(b, "rb").read()).digest()
    if meta.get("exam_packages_excluded"):
        return None if same else "TRAINING.json says the shipped model left the photo-exam packages out, but the model the tests read (digit_classifier_exam.lrw) is a different file"
    return "the two model files are the same but TRAINING.json does not say the photo-exam packages were left out" if same else None


if __name__ == "__main__":
    models = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "models")
    p = problem(models)
    print("model split check: " + (p or "OK"))
    sys.exit(1 if p else 0)
