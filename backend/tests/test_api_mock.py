"""End-to-end API test in mock mode: every model × task, no weights or GPU needed.

    cd backend && PORTAL_MOCK=1 python -m pytest -q tests     (or: python tests/test_api_mock.py)
"""
import io
import json
import os
import sys
import tempfile
import time
from pathlib import Path

os.environ["PORTAL_MOCK"] = "1"
os.environ.setdefault("PORTAL_WORK_DIR", tempfile.mkdtemp(prefix="fmportal_"))
os.environ["PORTAL_SETUP"] = "1"
os.environ["PORTAL_SETUP_DRYRUN"] = "1"                       # log setup commands, don't run them
os.environ["PORTAL_CONFIG"] = os.path.join(os.environ["PORTAL_WORK_DIR"], "config.yaml")   # never touch the real config
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import numpy as np
from PIL import Image, ImageDraw, ImageFilter
from fastapi.testclient import TestClient

import server  # noqa: E402

client = TestClient(server.app)


def fake_he(w, h, seed=0) -> bytes:
    """Pink/purple blobs on white — enough for the mock tissue detector."""
    rng = np.random.default_rng(seed)
    im = Image.new("RGB", (w, h), (246, 244, 248))
    d = ImageDraw.Draw(im)
    for _ in range(int(w * h / 500)):
        x, y, r = rng.integers(0, w), rng.integers(0, h), rng.integers(6, 30)
        col = (int(rng.integers(150, 230)), int(rng.integers(60, 130)), int(rng.integers(150, 210)))
        d.ellipse((x - r, y - r, x + r, y + r), fill=col)
    d.rectangle((0, 0, w // 5, h), fill=(246, 244, 248))  # background strip
    buf = io.BytesIO()
    im.filter(ImageFilter.GaussianBlur(1.2)).save(buf, "PNG")
    return buf.getvalue()


CLASSES = "tumour: glioblastoma | high-grade glioma\nnecrosis: necrotic tissue\nnormal: normal brain parenchyma"


def wait(job_id, timeout=120):
    t0 = time.time()
    while time.time() - t0 < timeout:
        j = client.get(f"/api/jobs/{job_id}").json()
        if j["status"] in ("done", "error"):
            return j
        time.sleep(0.05)
    raise TimeoutError(job_id)


def submit(model_id, task, tiles=0, wsi=None, params=None):
    files = [("tiles", (f"t{i}.png", fake_he(224, 224, i), "image/png")) for i in range(tiles)]
    if wsi:
        files.append(("wsi", ("slide.png", wsi, "image/png")))
    r = client.post("/api/jobs", data={"model_id": model_id, "task": task, "params": json.dumps(params or {})}, files=files)
    assert r.status_code == 200, r.text
    return wait(r.json()["id"])


def check_result(job):
    assert job["status"] == "done", (job["model_id"], job["task"], job["error"], job["log"][-5:])
    res = job["result"]
    assert res["mock"] is True and res["panels"]
    for p in res["panels"]:
        if p["type"] == "spatial":
            v = client.get(f"/api/jobs/{job['id']}/spatial/{p['id']}/0").json()
            assert len(v["values"]) == len(p["coords"])
        if p["type"] == "image":
            assert client.get(f"/api/jobs/{job['id']}/files/{p['src']}").status_code == 200
    for f in res["files"]:
        assert client.get(f"/api/jobs/{job['id']}/files/{f['name']}").status_code == 200


def test_health_and_models():
    h = client.get("/api/health").json()
    assert h["ok"] and h["mock"]
    m = client.get("/api/models").json()
    assert m["gigatime-flash"]["ready"] is False
    assert all(v["ready"] for k, v in m.items() if k != "gigatime-flash")


def test_all_models_all_tasks():
    reg = json.loads(server.REGISTRY_PATH.read_text(encoding="utf-8"))
    assert "benchmarks" in reg and "literature_references" in reg
    assert "dataset_cancer_sites" in reg and "dataset_modalities" in reg and len(reg["open_datasets"]) >= 30
    model_ids = {m["id"] for m in reg["models"]}
    for d in reg["open_datasets"]:
        assert d["cancer_scope"] in ("pan_cancer", "organ_specific"), d["id"]
        assert d["cancer_site"] in reg["dataset_cancer_sites"], d["id"]
        assert d["modality_group"] in reg["dataset_modalities"], d["id"]
        assert d["regime"] in ("matched", "unmatched"), d["id"]
        assert d.get("data_url") and d.get("paper_url") and d.get("citation") and d.get("tumor_types"), d["id"]
        assert set(d.get("compatible_models", [])).issubset(model_ids), d["id"]
    import scan_open_data
    assert scan_open_data.classify_modality("Visium spatial transcriptomics H&E slide") == "matched_he_spatial"
    assert scan_open_data.classify_modality("Orion CyCIF multiplex immunofluorescence H&E") == "matched_he_if"
    assert scan_open_data.classify_modality("Single-cell RNA-seq perturbation atlas") == "unmatched_tx"
    assert scan_open_data.classify_cancer_site("Human glioblastoma IDH-wildtype Visium") == "brain"
    assert scan_open_data.classify_cancer_site("NSCLC lung adenocarcinoma IMC") == "lung"
    assert scan_open_data.classify_cancer_site("HER2-positive breast carcinoma Xenium") == "breast"
    assert scan_open_data.classify_cancer_site("Gleason grading prostate adenocarcinoma") == "prostate"
    assert scan_open_data.classify_cancer_site("Pan-cancer glioblastoma and breast carcinoma") == "pan_cancer"
    assert scan_open_data.is_cancer_related("Invasive breast carcinoma") and not scan_open_data.is_cancer_related("Healthy donor liver")
    wsi = fake_he(1400, 1000, 99)
    n = 0
    for m in reg["models"]:
        assert m.get("paper_url") and m.get("paper_label") and m.get("citation"), m["id"]
        assert m.get("species") in ("human", "multi-species", "rodent"), m["id"]
        for task in m["tasks"]:
            params = {"classes": CLASSES, "mpp": 0.5, "max_patches": 60, "max_spots": 60, "k": 4}
            if reg["tasks"][task]["input"] == "tiles":
                job = submit(m["id"], task, tiles=5, params=params)
            else:
                job = submit(m["id"], task, wsi=wsi, params=params)
            check_result(job)
            if task in ("cell_tiles", "cell_wsi"):
                gj = client.get(f"/api/jobs/{job['id']}/files/cells.geojson").json()
                assert gj["type"] == "FeatureCollection" and len(gj["features"]) > 0
                feat = gj["features"][0]
                assert feat["properties"]["objectType"] == "cell"
                assert feat["properties"]["classification"]["name"] in m["cell_classes"]
            n += 1
    print(f"{n} model×task runs passed")


def test_rejects_bad_requests():
    assert client.post("/api/jobs", data={"model_id": "nope", "task": "embed_tiles"}).status_code == 404
    assert client.post("/api/jobs", data={"model_id": "uni_v1", "task": "st_wsi"}).status_code == 400
    assert client.post("/api/jobs", data={"model_id": "uni_v1", "task": "embed_tiles"}).status_code == 400
    r = client.post("/api/jobs", data={"model_id": "uni_v1", "task": "embed_wsi", "wsi_path": "/etc/passwd"})
    assert r.status_code in (400, 403)


def test_hardware_weights_perf():
    h = client.get("/api/health").json()
    hw = h["hardware"]
    assert hw["cpu_cores"] and "gpus" in hw and "warnings" in hw
    w = client.get("/api/weights").json()
    assert w["uni_v1"]["overall"] == "missing" and w["uni_v1"]["missing_gb"] > 1
    assert w["slide:chief"]["overall"] == "manual"
    assert w["seg:otsu"]["overall"] == "none"
    # slide encoders include their patch encoder's weights
    assert {p["model"] for p in w["slide:titan"]["parts"]} == {"slide:titan", "conch_v15"}
    acc = client.post("/api/weights/access").json()
    assert acc and all(v == "ok" for v in acc.values())
    assert client.post("/api/weights/stpath/download").status_code == 200
    for _ in range(100):
        st = client.get("/api/weights").json()["stpath"]
        if st["download"] == "done":
            break
        time.sleep(0.1)
    assert st["overall"] == "cached", st
    assert client.get("/api/weights").json()["gigapath"]["overall"] == "cached"   # shared component
    assert client.post("/api/weights/nope/download").status_code == 404
    assert isinstance(client.get("/api/perf").json(), dict)


def test_setup_wizard_api():
    st = client.get("/api/setup/status").json()
    assert [x["id"] for x in st["steps"]] == ["torch", "trident", "gigatime", "hex", "stpath", "cellpheno"]
    assert "probe" in st and st["dry_run"] is True
    r = client.post("/api/setup/run/torch").json()
    assert r["step"] == "torch"
    for _ in range(100):
        t = client.get("/api/setup/task").json()
        if t["status"] != "running":
            break
        time.sleep(0.05)
    assert t["status"] == "done" and any("torch" in ln for ln in t["log"]), t
    assert any("--torch-backend=auto" in ln or "pip install" in ln for ln in t["log"])
    assert client.post("/api/setup/run/rm-rf").status_code == 404        # only fixed step ids
    assert client.post("/api/setup/hf_token", json={"token": "nope"}).status_code == 400
    assert client.post("/api/setup/hf_token", json={"token": "hf_dummy"}).json()["user"] == "dry-run-user"
    d = tempfile.mkdtemp()
    assert client.post("/api/setup/wsi_roots", json={"paths": [d]}).json()["wsi_roots"] == [str(Path(d).resolve())]
    assert client.post("/api/setup/wsi_roots", json={"paths": ["/definitely/not/here"]}).status_code == 400
    assert client.post("/api/setup/mode", json={"mock": True}).json()["mock"] is True
    import yaml
    cfg = yaml.safe_load(open(os.environ["PORTAL_CONFIG"]))
    assert cfg["mock"] is True and cfg["allowed_wsi_roots"]
    assert client.post("/api/setup/finish").json()["setup_enabled"] is False
    assert client.get("/api/setup/status").status_code == 403            # locked after finishing
    server.settings.setup_enabled = True                                # restore for other tests


def test_qupath_bridge_workflow():
    qp = client.get("/api/qupath/models").json()
    assert qp["mock"] is True and len(qp["models"]) >= 12
    ids = {m["id"] for m in qp["models"]}
    assert {"cellvit_pp_uni", "hover_next", "nulite", "hover_net", "instanseg_he", "cuca", "seg:hest"}.issubset(ids)
    assert all(m["ready"] for m in qp["models"])

    # Simulate QuPath cropping two 256×256 20x tiles from a 40x WSI (2.0 level-0 px per tile px) at (42500, 31200)
    origins = [[42500.0, 31200.0, 2.0, 2.0], [43012.0, 31200.0, 2.0, 2.0]]
    job = submit("cellvit_pp_uni", "cell_tiles", tiles=2, params={"tile_origins": origins, "mpp": 0.25})
    check_result(job)
    gj = client.get(f"/api/jobs/{job['id']}/files/cells.geojson").json()
    assert gj["type"] == "FeatureCollection" and len(gj["features"]) >= 2
    for feat in gj["features"]:
        t_idx = feat["properties"]["measurements"]["Tile index"]
        ox, oy, sx, sy = origins[t_idx]
        ring = feat["geometry"]["coordinates"][0]
        assert ring[0] == ring[-1] and len(ring) >= 4
        for x, y in ring:
            assert ox - 30.0 <= x <= ox + 256.0 * sx + 30.0, (t_idx, x, ox)
            assert oy - 30.0 <= y <= oy + 256.0 * sy + 30.0, (t_idx, y, oy)
    csv_txt = client.get(f"/api/jobs/{job['id']}/files/cells.csv").text
    assert "x_level0_px,y_level0_px" in csv_txt.splitlines()[0]

    groovy_path = server.REGISTRY_PATH.parent / "install" / "qupath_bridge.groovy"
    assert groovy_path.is_file()
    gtxt = groovy_path.read_text(encoding="utf-8")
    assert "/api/qupath/models" in gtxt and "tile_origins" in gtxt and "PathIO.readObjects" in gtxt


if __name__ == "__main__":
    test_setup_wizard_api()
    test_hardware_weights_perf()
    test_health_and_models()
    test_qupath_bridge_workflow()
    test_all_models_all_tasks()
    test_rejects_bad_requests()
    print("OK")
