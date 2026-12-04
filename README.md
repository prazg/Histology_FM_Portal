# Histology FM Portal

A graphical front end for **64 open-weight clinical and preclinical histology foundation and cell-phenotyping models** — with verified paper links, one-click BibTeX citations, an **Open Data** catalogue & live repository scanner (44 oncology datasets across Zenodo, *Nature Scientific Data*, Hugging Face Datasets, TCIA/IDC, CELLxGENE), species/scope filtering (human clinical, multi-species & veterinary, and rodent toxicologic pathology), and interactive result viewers. It is a static site that can be hosted on GitHub Pages (`docs/`), plus a small FastAPI inference server (`backend/`) that you run on a GPU machine.

Choose a model, give it tiles or a whole slide, and the portal returns outputs that match the model type:

| Model family | Outputs in the portal |
|---|---|
| Patch encoders (UNI, UNI2-h, Virchow2, Prov-GigaPath, H-optimus, Phikon, Hibou-L/B, Kaiko, …) | Embeddings (.h5); PCA scatter coloured by k-means cluster; cosine-similarity matrix. On a slide: spatial cluster map and a PCA-as-RGB map |
| Vision–language & Toxicologic QA (CONCH, MUSK, KEEP, PLIP, QuiltNet, Loki/OmiCLIP, TissueDecision-9B) | Zero-shot classification from your own prompts (or preclinical toxicologic presets); structured rodent toxicologic VLM decisions & rationales (`TissueDecision-9B`); per-class slide heatmaps |
| Slide encoders (TITAN, PRISM, PRISM2, CHIEF, GigaPath slide, MADELEINE, FEATHER, CARE) | One embedding per slide; TITAN also does slide-level zero-shot classification |
| Cell & nuclei phenotyping (CellViT++, CellViT-SAM-H/256, HoVer-NeXt, NuLite-H, HoVer-Net, StarDist H&E, InstanSeg, CUCA) | Nuclear/cell boundary overlays; per-tile & slide-wide TME cell-type composition (5-class PanNuke, 6/7-class Lizard+, 12-class Xenium-aligned CUCA); QuPath-ready `.geojson` & `.csv` |
| Virtual multiplex (GigaTIME 23-ch, HEX 48-marker) | Marker maps per tile; per-marker spatial maps over the slide; marker summary tables |
| Spatial transcriptomics (STPath human pan-organ, DeepSpot-M mouse) | Predicted log1p expression per spot (.h5ad / .csv) and interactive spatial gene maps for human HGNC or mouse MGI symbols |
| Tissue & mouse anatomy segmentation (HEST, GrandQC, TiSAM MegaMouse, Otsu) | Contour overlay; 52-class mouse anatomical compartment breakdown (`TiSAM`); GeoJSON that opens in QuPath |

```
GitHub Pages (docs/)  ──HTTPS/localhost──▶  backend/server.py (your GPU)
  64-model catalogue,                          TRIDENT: WSI reading, segmentation,
  Papers & Open Data                           patching, patch + slide encoders
  tabs, BibTeX, viewers                        + runners: CellViT++/HoVer-NeXt/NuLite/HoVer-Net/
  (no images leave                             InstanSeg/CUCA cell phenotyping, CONCH/MUSK/KEEP/PLIP
   your network)                               zero-shot, TissueDecision-9B, GigaTIME, HEX, STPath, TiSAM
```

GitHub Pages cannot run Python or a GPU, so the page itself never runs a model. Images and slides go only from your browser to *your* server.

> **Want to run models on your own computer or server?** Open the portal: it offers a **guided setup** that hands you a one-line installer and then walks you through PyTorch, TRIDENT, Hugging Face access and weights one step at a time. Prefer to do it by hand, or using a cluster? See **[SETUP.md](SETUP.md)**.

## Quick start

### 1. Try it without a GPU
Open **Connect → Demo**. This generates synthetic outputs in the browser so you can explore every viewer. The results are clearly labelled as synthetic.

To exercise the real API end to end without weights, run the server in mock mode:
```bash
cd backend
MOCK=1 bash start_server.sh          # Windows: .\start_server.ps1 -Mock
python tests/test_api_mock.py        # runs every model × task (104 runs) plus the weights/hardware API
```

### 2. Run real models
```bash
cd backend
pip install -r requirements.txt                        # install torch/torchvision for your CUDA first
git clone https://github.com/mahmoodlab/TRIDENT external/TRIDENT
pip install -e "external/TRIDENT[patch-encoders,slide-encoders]"
trident-doctor --profile patch-encoders --check-gated  # tells you which gated models you can access
# optional runners
pip install git+https://github.com/Mahmoodlab/CONCH.git                      # CONCH zero-shot
git clone https://github.com/prov-gigatime/GigaTIME external/GigaTIME        # GigaTIME
git clone https://github.com/lilab-stanford/HEX external/HEX                 # HEX (+ MUSK package)
git clone https://github.com/Graph-and-Geometric-Learning/STPath external/STPath
git clone https://github.com/ratschlab/DeepSpotM external/DeepSpotM          # Mouse spatial transcriptomics
git clone https://github.com/Kiemen-Lab/tisam external/tisam                 # MegaMouse 52-class mouse segmentation
pip install cellvit instanseg-torch tiatoolbox                               # Single-cell H&E segmentation & cell classification
git clone https://github.com/digitalpathologybern/hover_next_inference external/hover_next
git clone https://github.com/CosmoIknosLab/NuLite external/NuLite
git clone https://github.com/lyotvincent/CUCA external/CUCA
cp config.example.yaml config.yaml                     # set origins, portal_key, slide folders, repo paths
hf auth login                                          # once; accept each gated model's terms on its HF page first
python check_setup.py                                  # hardware, what's missing, which models suit this machine
bash start_server.sh                                    # Windows: .\start_server.ps1
```
In the portal, open **Connect → My server**, enter `http://127.0.0.1:8000` and your portal key, then click **Connect**. The status card shows the server's CPU, RAM, GPU and PyTorch build, which models are ready, and what is missing for the rest. Then use **Model weights on your server → Download the ones that suit this hardware**, so the first run doesn't wait on downloads.

**HPC (Slurm):** edit the `CHANGE_ME` lines in `backend/hpc/serve_slurm.sbatch` (partition, GPU request, environment), then `sbatch hpc/serve_slurm.sbatch`. The job log prints the exact `ssh -N -L …` tunnel command to run on your laptop. The script refuses to start without a `portal_key`, because compute nodes are shared. Set `HF_HOME` to shared lab storage so each model is downloaded once for the whole group.

**Remote GPU (HPC node or cloud):** forward the port with `ssh -L 8000:127.0.0.1:8000 <gpu-node>` and keep the URL as `http://127.0.0.1:8000`. Alternatively, put the server behind an HTTPS tunnel. A page served over HTTPS (GitHub Pages) can call `http://127.0.0.1`, but not plain-HTTP remote hosts. Chromium may ask you once for permission to reach the local network. The server sends `Access-Control-Allow-Private-Network: true` for browsers that check that header.

### 3. Run models directly from QuPath over SSH (`qupath_bridge.groovy`)
`docs/install/qupath_bridge.groovy` (also downloadable from **Connect → QuPath + SSH GPU bridge** or any cell/segmentation model drawer) connects desktop **QuPath 0.5–0.7** directly to your local or SSH-tunneled backend using only built-in JDK HTTP + `PathIO` APIs (zero extra JARs):

```bash
# 1. Start backend on your GPU workstation or Slurm node, then forward port 8000 to your laptop:
ssh -N -L 8000:127.0.0.1:8000 user@gpu-node
```
2. Open a slide in QuPath, drag `docs/install/qupath_bridge.groovy` into **Automate → Script editor**, and click **Run**:
   - **Selected ROI mode (works on local laptop slides):** crops magnification-matched tiles (`20x` / `40x`) inside your drawn QuPath annotation(s), uploads them over the SSH tunnel, runs `CellViT++`, `HoVer-NeXt`, `NuLite-H`, `HoVer-Net`, `StarDist`, `InstanSeg`, or `CUCA`, reprojects every cell polygon to exact level-0 slide coordinates (`tile_origins`), filters to freehand ROI boundaries, and attaches classified `PathCellObject` detections to your annotations.
   - **Whole-slide server mode (0 MB upload):** sends a server-side `wsi_path` (inside `allowed_wsi_roots`) for full-slide cell phenotyping (`cell_wsi`) or tissue/organ segmentation (`HEST`, `GrandQC`, `TiSAM MegaMouse`).
   - **Headless CLI batch mode:**
     ```bash
     QuPath script -p project.qpproj docs/install/qupath_bridge.groovy \
       -Dportal.headless=true -Dportal.url=http://127.0.0.1:8000 \
       -Dportal.key=YOUR_KEY -Dportal.model=cellvit_pp_uni -Dportal.scope=roi_all
     ```

## Hardware advice
- **The server's hardware is what counts**, because that's where models run. `/api/health` reports CPU cores, RAM, every CUDA GPU (name, total and free memory), the PyTorch version and CUDA build, and Apple MPS. It also flags the commonest silent problem: an NVIDIA GPU is installed but PyTorch is a CPU-only build, so the GPU sits idle.
- **When no server is connected**, the page reads this computer's hardware through the browser: CPU threads, approximate memory, and the GPU name (via WebGL/WebGPU). Browsers cannot see GPU memory or CUDA, so this advice is worded as a hint ("an NVIDIA GPU is visible — run the server here").
- **Each model gets a hardware badge** (*Fits your GPU*, *Tight on your GPU*, *CPU OK*, *CPU: tiles only*, *Slow on CPU*, *Needs a GPU*). The badge comes from the model's verified weight size (Hugging Face file listings, including the patch encoder that a slide encoder or STPath depends on) compared with the server's GPU memory and RAM. The thresholds are a rule of thumb, kept in `hardware_rules` in `models.json`, and the page labels them that way.
- **Measured numbers replace the rule of thumb.** After each real job the server records items per second and peak GPU memory (`work/perf.jsonl`). The portal then shows *measured on your server* figures, plus an estimated time for the tiles you've selected. A model's first run includes its download time, which is why the median of several runs is shown.

## Model weights — don't put them in the repository
Committing weights to GitHub is the wrong place for them:
- **Licences.** Most of these models are CC-BY-NC-ND or under gated terms that each user must accept themselves. Re-hosting the weights redistributes them, which those terms don't allow.
- **Size.** GitHub rejects files over 100 MB, and LFS quotas are small. The registry's unique weight files total about 77 GB (Hugging Face file listings, 2026-11-09); a single ViT-g checkpoint is about 4.5 GB, and PRISM2 is about 18 GB.
- **No benefit.** GitHub Pages serves only the static page, so weights there would never reach the GPU.

What the portal does instead:
- **One cache on the server.** Weights go to the standard Hugging Face cache (`HF_HOME`), the same place TRIDENT, timm and transformers read from. On a cluster, point `HF_HOME` at shared storage so the lab downloads each model once.
- **Weights manager** (Connect page, and each model's panel):
  - shows which models are already cached and how much is still to download;
  - checks your Hugging Face access to every gated repo in one click;
  - downloads in the background: one model at a time, everything that suits this hardware, or everything you can access;
  - refuses a bulk download that would not fit in the free disk space.
- **Manual commands.** Every model panel lists the exact `hf download <repo> <files>` commands, for anyone who prefers the terminal or works offline.

## Security
- **Always set `portal_key`** before the server can be reached by anything other than your own machine. Every API call requires the key.
- `origins` limits which web pages can call the server. Set it to your Pages origin.
- Slides can be read by server path only from folders listed in `allowed_wsi_roots`. Paths are resolved, and anything outside those folders is refused.
- A Hugging Face token entered in the portal stays in that browser tab (sessionStorage). It is attached to each job and cleared from the job when the job finishes. Logging in on the server (`hf auth login`) avoids sending a token at all.

## How the registry was verified
`docs/models.json` is the single source of truth for both the portal and the server. It was checked on 2026-10-29 against:
- **TRIDENT README encoder tables**: names, embedding dimensions, patch size and magnification, licence, gating.
- **Model cards and READMEs**: CONCH, MUSK, KEEP, PLIP, QuiltNet, TITAN, GigaTIME, HEX, STPath. These cover loading calls, text-encoding APIs, preprocessing and channel order.

Where a source is silent, the registry says so in `notes`. For example, PLIP and STPath state no licence on their model cards; MUSK and KEEP document no logit scale, so the portal uses 100 and labels the resulting probabilities as uncalibrated; and the slide patch size/magnification for PLIP and QuiltNet are portal defaults.

## Testing status — please read
- **Tested here:** the API and every model × task combination in mock mode (95 runs); the hardware, weights and speed endpoints (mock downloads, access check, perf summary); every viewer and the hardware/weights UI in a headless browser (desktop and mobile, light and dark); no console errors. The hardware-fit logic was checked against simulated 10 GB, 24 GB and 80 GB GPUs and a CPU-only machine.
- **Not tested here:** real inference, real downloads of gated weights, and detection of a real CUDA GPU. The build environment had no GPU, PyTorch or gated weights. Every real-mode call follows the model's own documented API (listed above), but the first real run of each runner should be checked against the model's reference notebook. Start with one slide at a low `max patches`.
- **GigaTIME-Flash** is catalogue-only. Its model class is defined inside a notebook, not an importable module.

## Model coverage

| Family | Model | Registry id | Output | Licence | Gated | Tasks |
|---|---|---|---|---|---|---|
| Patch encoders | UNI | `uni_v1` | 1024-d | CC-BY-NC-ND-4.0 | yes | Embed tiles, Embed a slide |
| Patch encoders | UNI2-h | `uni_v2` | 1536-d | CC-BY-NC-ND-4.0 | yes | Embed tiles, Embed a slide |
| Patch encoders | CONCH v1.5 | `conch_v15` | 768-d | CC-BY-NC-ND-4.0 | yes | Embed tiles, Embed a slide |
| Patch encoders | Virchow | `virchow` | 2560-d | Apache-2.0 | yes | Embed tiles, Embed a slide |
| Patch encoders | Virchow2 | `virchow2` | 2560-d | CC-BY-NC-ND-4.0 | yes | Embed tiles, Embed a slide |
| Patch encoders | Virchow2 (CLS only) | `virchow2-cls` | 1280-d | CC-BY-NC-ND-4.0 | yes | Embed tiles, Embed a slide |
| Patch encoders | Phikon | `phikon` | 768-d | Owkin non-commercial | no | Embed tiles, Embed a slide |
| Patch encoders | Phikon-v2 | `phikon_v2` | 1024-d | Owkin non-commercial | no | Embed tiles, Embed a slide |
| Patch encoders | Prov-GigaPath (tile) | `gigapath` | 1536-d | Apache-2.0 | yes | Embed tiles, Embed a slide |
| Patch encoders | Prov-GigaPath-Flash (tile) | `gigapath-flash` | 384-d | Apache-2.0 | yes | Embed tiles, Embed a slide |
| Patch encoders | H-optimus-0 | `hoptimus0` | 1536-d | Apache-2.0 | yes | Embed tiles, Embed a slide |
| Patch encoders | H-optimus-1 | `hoptimus1` | 1536-d | CC-BY-NC-ND-4.0 | yes | Embed tiles, Embed a slide |
| Patch encoders | H0-mini | `h0-mini` | 768 / 1536-d | CC-BY-NC-ND-4.0 | yes | Embed tiles, Embed a slide |
| Patch encoders | Midnight-12k | `midnight12k` | 3072-d | MIT | no | Embed tiles, Embed a slide |
| Patch encoders | OpenMidnight | `openmidnight` | 1536-d | Apache-2.0 | yes | Embed tiles, Embed a slide |
| Patch encoders | GPFM | `gpfm` | 1024-d | MIT | no | Embed tiles, Embed a slide |
| Patch encoders | GenBio-PathFM | `genbio-pathfm` | 4608-d | GenBio AI Community | no | Embed tiles, Embed a slide |
| Patch encoders | Hibou-L | `hibou_l` | 1024-d | Apache-2.0 | no | Embed tiles, Embed a slide |
| Patch encoders | Hibou-B | `hibou_b` | 768-d | Apache-2.0 | no | Embed tiles, Embed a slide |
| Patch encoders | Phaet | `phaet` | 1024-d | Waiv non-commercial | yes | Embed tiles, Embed a slide |
| Patch encoders | Mascaret | `mascaret` | 1536 / 3072-d | Waiv non-commercial | yes | Embed tiles, Embed a slide |
| Patch encoders | Lunit DINO ViT-S/8 | `lunit-vits8` | 384-d | Lunit non-commercial | no | Embed tiles, Embed a slide |
| Patch encoders | Kaiko ViT-S/8 | `kaiko-vits8` | 384-d | Kaiko non-commercial | no | Embed tiles, Embed a slide |
| Patch encoders | Kaiko ViT-S/16 | `kaiko-vits16` | 384-d | Kaiko non-commercial | no | Embed tiles, Embed a slide |
| Patch encoders | Kaiko ViT-B/8 | `kaiko-vitb8` | 768-d | Kaiko non-commercial | no | Embed tiles, Embed a slide |
| Patch encoders | Kaiko ViT-B/16 | `kaiko-vitb16` | 768-d | Kaiko non-commercial | no | Embed tiles, Embed a slide |
| Patch encoders | Kaiko ViT-L/14 | `kaiko-vitl14` | 1024-d | Kaiko non-commercial | no | Embed tiles, Embed a slide |
| Patch encoders | CTransPath (CHIEF weights) | `ctranspath` | 768-d | GPL-3.0 | no | Embed tiles, Embed a slide |
| Patch encoders | ResNet-50 (ImageNet) | `resnet50` | 1024-d | BSD-3-Clause | no | Embed tiles, Embed a slide |
| Vision–language | CONCH | `conch_v1` | 512-d | CC-BY-NC-ND-4.0 | yes | Zero-shot classify tiles, Zero-shot map a slide, Embed tiles, Embed a slide |
| Vision–language | MUSK | `musk` | 1024-d | CC-BY-NC-ND-4.0 | yes | Zero-shot classify tiles, Zero-shot map a slide, Embed tiles, Embed a slide |
| Vision–language | KEEP | `keep` | 768-d | MIT | no | Zero-shot classify tiles, Zero-shot map a slide, Embed tiles, Embed a slide |
| Vision–language | PLIP | `plip` | 512-d | Not stated on model card | no | Zero-shot classify tiles, Zero-shot map a slide, Embed tiles, Embed a slide |
| Vision–language | QuiltNet-B-32 | `quiltnet_b32` | 512-d | MIT | no | Zero-shot classify tiles, Zero-shot map a slide, Embed tiles, Embed a slide |
| Vision–language | Loki (OmiCLIP) | `loki` | 768-d | Apache-2.0 / Academic | no | Zero-shot classify tiles, Zero-shot map a slide, Embed tiles, Embed a slide |
| Vision–language | TissueDecision-9B | `tissuedecision_9b` | Rodent ToxPath VLM | CC-BY-SA-4.0 | no | Toxicologic / VLM decision QA |
| Slide encoders | TITAN | `slide:titan` | — | CC-BY-NC-ND-4.0 | yes | Slide embedding, Zero-shot classify a slide |
| Slide encoders | PRISM | `slide:prism` | — | CC-BY-NC-ND-4.0 | yes | Slide embedding |
| Slide encoders | PRISM2 | `slide:prism2` | — | CC-BY-NC-ND-4.0 | yes | Slide embedding |
| Slide encoders | CHIEF | `slide:chief` | — | AGPL-3.0 | no | Slide embedding |
| Slide encoders | Prov-GigaPath (slide) | `slide:gigapath` | — | Apache-2.0 | yes | Slide embedding |
| Slide encoders | Prov-GigaPath-Flash (slide) | `slide:gigapath-flash` | — | Apache-2.0 | yes | Slide embedding |
| Slide encoders | MADELEINE | `slide:madeleine` | — | MIT | yes | Slide embedding |
| Slide encoders | FEATHER (CONCH v1.5) | `slide:feather` | — | CC-BY-NC-ND-4.0 | yes | Slide embedding |
| Slide encoders | FEATHER (UNI2-h) | `slide:feather_uni_v2` | — | CC-BY-NC-ND-4.0 | yes | Slide embedding |
| Slide encoders | CARE | `slide:care` | — | CC-BY-NC-4.0 | yes | Slide embedding |
| Cell & nuclei phenotyping | CellViT++ (UNI / SAM-H) | `cellvit_pp_uni` | 5+ cell types + GeoJSON | Apache-2.0 (code); CC-BY-NC-ND / NC-SA | yes | Segment & classify cells (tiles), Map cell types on a slide |
| Cell & nuclei phenotyping | CellViT-SAM-H (PanNuke) | `cellvit_sam_h` | 5 cell types + GeoJSON | Apache-2.0 (code); CC-BY-NC-SA-4.0 | no | Segment & classify cells (tiles), Map cell types on a slide |
| Cell & nuclei phenotyping | CellViT-256 (PanNuke) | `cellvit_256` | 5 cell types + GeoJSON | Apache-2.0 (code); CC-BY-NC-SA-4.0 | no | Segment & classify cells (tiles), Map cell types on a slide |
| Cell & nuclei phenotyping | HoVer-NeXt (Lizard+ / PanNuke) | `hover_next` | 7 cell types + GeoJSON | GPL-3.0 (code); CC-BY-NC-SA-4.0 | no | Segment & classify cells (tiles), Map cell types on a slide |
| Cell & nuclei phenotyping | NuLite-H (FastViT PanNuke) | `nulite` | 5 cell types + GeoJSON | Apache-2.0 (code); CC-BY-NC-SA-4.0 | no | Segment & classify cells (tiles), Map cell types on a slide |
| Cell & nuclei phenotyping | HoVer-Net (TIAToolbox) | `hover_net` | 5 cell types + GeoJSON | BSD-3-Clause / MIT (code); CC-BY-NC-SA-4.0 | no | Segment & classify cells (tiles), Map cell types on a slide |
| Cell & nuclei phenotyping | StarDist H&E (CoNIC 6-Class) | `stardist_conic` | 6 cell types + GeoJSON | BSD-3-Clause / CC-BY-NC-SA-4.0 | no | Segment & classify cells (tiles), Map cell types on a slide |
| Cell & nuclei phenotyping | InstanSeg Brightfield H&E | `instanseg_he` | 4 morpho types + GeoJSON | BSD-3-Clause | no | Segment & classify cells (tiles), Map cell types on a slide |
| Cell & nuclei phenotyping | CUCA (Cross-Modal Fine-Grained TME) | `cuca` | 12 TME cell types + GeoJSON | MIT / Academic | no | Segment & classify cells (tiles), Map cell types on a slide |
| Virtual multiplex | GigaTIME | `gigatime` | 23 markers | Apache-2.0 (GitHub); HF terms must be accepted | yes | Virtual multiplex on tiles, Virtual multiplex on a slide |
| Virtual multiplex | GigaTIME-Flash | `gigatime-flash` | 23 markers | Apache-2.0 (GitHub) | yes | catalogue only |
| Virtual multiplex | HEX (nolan48) | `hex_nolan48` | 48 markers | CC-BY-NC-ND-4.0 | no | Virtual multiplex on tiles, Virtual multiplex on a slide |
| Spatial transcriptomics | STPath | `stpath` | — | Not stated on model card | no | Predict spatial expression |
| Spatial transcriptomics | DeepSpot-M (Mouse ST) | `deepspot_m` | Mouse MGI genes | MIT | no | Predict spatial expression |
| Tissue segmentation | HEST tissue segmenter | `seg:hest` | — | CC-BY-NC-SA-4.0 | no | Segment tissue |
| Tissue segmentation | GrandQC tissue segmenter | `seg:grandqc` | — | CC-BY-NC-SA-4.0 | no | Segment tissue |
| Tissue segmentation | TiSAM (MegaMouse) | `tisam_megamouse` | 52 mouse classes | Apache-2.0 / Academic | no | Segment tissue |
| Tissue segmentation | Otsu threshold | `seg:otsu` | — | No weights | no | Segment tissue |

## Open-access oncology datasets (`Open Data` tab)
The **Open Data** tab (`#data`) indexes **44 verified cancer-only open-access datasets** across **Zenodo**, ***Nature Scientific Data***, **Hugging Face Datasets**, **NCI IDC / TCIA / HTAN**, **Harvard Dataverse**, and **Weizmann 3CA / CZ CELLxGENE**, split into **Pan-Cancer** and **Organ-Specific** cohorts with complete 6-modality coverage across priority **Brain, Lung, Breast, and Prostate** cancers:

| Cancer cohort | Scope | Matched (H&E+Spatial, H&E+IF/IHC, Multi-Omics/VQA) | Unmatched (H&E, Nuclei/Cell Types, Spatial Omics/IMC, scRNA-seq) |
|---|---|---|---|
| **★ Brain** | Organ-specific | Ravi GBM Visium+H&E, Coy GBM t-CyCIF+H&E (`HTAN`), Greenwald Glioma Visium+CODEX+H&E (`Zenodo`), Ivy GAP GBM | EBRAINS Digital Brain Tumour Atlas (`Scientific Data`), Karimi Brain IMC (`Zenodo`), GBmap (1.1M GBM cells) |
| **★ Lung** | Organ-specific | NSCLC 10x Xenium & Visium HD + H&E, DeepLIIF NSCLC IHC/mpIF, CPTAC-LUAD/LSCC & NLST | ANORAK LUAD Growth Patterns & `SPIDER-thorax` (`HF` + `Zenodo`), Sorin Lung IMC (`Zenodo`) & Lung t-CyCIF (`Scientific Data`), Salcher LuCA (1.28M NSCLC cells) |
| **★ Breast** | Organ-specific | Janesick Same-Block Xenium+Visium+IF+H&E (`CAMEO-Breast`), HER2ST (`Zenodo`), ACROBAT (`Scientific Data`), BCI & MIST | BRACS, CAMELYON16/17 & PCam (`Zenodo` + `HF`), Basel/Zurich & METABRIC Breast IMC (`Zenodo`), Wu Breast scRNA-seq Atlas |
| **★ Prostate** | Organ-specific | Erickson Clonal Prostate Visium+H&E (`HEST-1k`), PESO & PRECISE Restained H&E+P63/CK8/18 IHC (`Zenodo`), TCGA-PRAD Multi-Omics (`IDC`) | PANDA, PANDA-PLUS & AGGC Gleason WSIs, Prostate 10x Xenium & SODB Slices, Hirz & Chen Prostate scRNA-seq (`3CA`) |
| **Pan-Cancer** | Multi-organ | HEST-1k Cancer (`HF`), STHELAR (`Scientific Data` + `HF`), H&Enium Single-Cell H&E+Xenium (`HF`), SegPath IF-Restained 8-Cell-Type H&E (`Zenodo`), STimage-1K4M & ST-Bank, HTAN mIF+H&E, Same-Tissue Xenium+COMET+H&E (`Zenodo`), TCGA & CPTAC, Quilt-1M / VQA | PanNuke 189k 5-Class Nuclei (`HF`), HISTAI (>112k WSIs), SPIDER & MIDOG++, SpatialCorpus-110M TME (`HF`), Tahoe-100M & Weizmann 3CA |
| **Other Solid** | Cell Types & mIF | Orion-CRC & MIPHEI same-section H&E + 18-plex CyCIF, TCIA HNSCC-mIF-mIHC | PUMA Melanoma 10-Class Nuclei (`Zenodo` + `HF`, CC0), Lizard & CoNIC ~495k 6-Class CRC Nuclei (`Zenodo`), Schürch / Nolan 56-marker CODEX CRC |

Each dataset links directly to its repository deposit, peer-reviewed data descriptor, copyable download/Python snippet, BibTeX entry, and compatible runnable models in this portal. You can also scan Zenodo, *Scientific Data*, and Hugging Face live for oncology datasets from the browser or via the CLI utility:

```bash
python backend/scan_open_data.py --cancer brain
python backend/scan_open_data.py --cancer prostate
python backend/scan_open_data.py --all-priority --out oncology_data_candidates.json
```

## Adding a model
1. Add an entry to `docs/models.json` with `id`, `category`, `runner`, `tasks` and licence fields. The portal picks it up automatically.
2. If TRIDENT already supports it, set `runner: "trident_patch"` (or `"trident_slide"`) and `trident_name`. Nothing else is needed.
3. Otherwise, add a module under `backend/runners/` that returns `{"summary": [...], "panels": [...]}` using the existing panel types (`scatter`, `matrix`, `bars`, `spatial`, `channels`, `vector`, `table`, `image`, `note`), and register it in `runners/__init__.py`.

## Licence and use
Created and curated by Prajwal Ghimire. 
CopyRight @Prajwal Ghimire
Each model keeps its own licence, and most are **non-commercial** (CC-BY-NC-ND-4.0 and similar). TRIDENT itself is CC-BY-NC-ND-4.0. For research use only; not for clinical decision-making.

---

<!-- PRAZG_SUITE_README_START -->
## Open Neuro & Pathology AI Suite

Part of the open-access neurosurgery, neuroimaging, neuro-oncology, and computational pathology web suite by [@prazg](https://github.com/prazg):

| Tool | Live App | Repository | Focus |
|---|---|---|---|
| **NeuroScope-RANO** | [Open App](https://prazg.github.io/neuroscope-rano/) | [`prazg/neuroscope-rano`](https://github.com/prazg/neuroscope-rano) | Zero-upload NIfTI MRI volumetrics, RANO 2.0, RANO-Resect (EOR) & AI segmentation QA |
| **OpenNeuroAtlas** | [Open App](https://prazg.github.io/openneuroatlas/) | [`prazg/openneuroatlas`](https://github.com/prazg/openneuroatlas) | Living registry of 44 open neurosurgery & neuroimaging datasets, foundation models & MICCAI benchmarks |
| **CNS5-Audit** | [Open App](https://prazg.github.io/cns5-audit/) | [`prazg/cns5-audit`](https://github.com/prazg/cns5-audit) | WHO CNS5 (2021) classifier, RANO 2.0 / RANO-BM / RANO-Resect calculators & CLAIM/TRIPOD+AI leakage auditor |
| **NeuroCorridor-3D** | [Open App](https://prazg.github.io/neurocorridor-3d/) | [`prazg/neurocorridor-3d`](https://github.com/prazg/neurocorridor-3d) | Interactive 3D MNI-152 eloquent neuroanatomy, white-matter tractography & surgical corridor sandbox |
| **3D Neurosurgical Atlas** | [Open App](https://prazg.github.io/3D_Neurosurgical_Atlas/) | [`prazg/3D_Neurosurgical_Atlas`](https://github.com/prazg/3D_Neurosurgical_Atlas) | Interactive browser-based 3D atlas of craniospinal anatomy, 76 walkthroughs & neuro-oncological pathology |
| **Brain Trials Finder** | [Open App](https://prazg.github.io/brain_trials_finder/) | [`prazg/brain_trials_finder`](https://github.com/prazg/brain_trials_finder) | Discovers actively recruiting neuro-oncology clinical trials across ClinicalTrials.gov, ISRCTN, EU CTIS & WHO ICTRP |
| **Brain Radiology FM** | [Open App](https://prazg.github.io/Brain_Radiology_FM_Portal/) | [`prazg/Brain_Radiology_FM_Portal`](https://github.com/prazg/Brain_Radiology_FM_Portal) | Interactive PACS portal & GPU runner for 28 open-weight 3D Brain MRI, Head CT & fMRI foundation models |
| **Histology FM** *(this repo)* | [Open App](https://prazg.github.io/Histology_FM_Portal/) | [`prazg/Histology_FM_Portal`](https://github.com/prazg/Histology_FM_Portal) | Graphical frontend & GPU runner for 64 open-weight clinical & preclinical histology foundation & cell-phenotyping models |
| **Animal Pathology FM** | [Open App](https://prazg.github.io/Animal_Pathology_FM_Portal/) | [`prazg/Animal_Pathology_FM_Portal`](https://github.com/prazg/Animal_Pathology_FM_Portal) | Frontend & local runner for open-weight preclinical, rodent & veterinary pathology foundation models |
| **Remote DICOM Viewer** | [Open App](https://prazg.github.io/Remote_Dicom_Viewer/) | [`prazg/Remote_Dicom_Viewer`](https://github.com/prazg/Remote_Dicom_Viewer) | Secure browser-based DICOM viewer for sending scans for remote radiological reporting |

<!-- PRAZG_SUITE_README_END -->
