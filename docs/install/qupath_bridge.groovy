/**
 * Histology FM Portal — QuPath + SSH GPU Connector (qupath_bridge.groovy)
 * Compatible with QuPath 0.5.x, 0.6.x, and 0.7.x (JDK 17/21, zero external JARs).
 *
 * Connects QuPath to your local or SSH-tunneled Histology FM Portal backend to run:
 *   • CellViT++ (UNI / SAM-H), CellViT-SAM-H, CellViT-256
 *   • HoVer-NeXt (Lizard+ 7-class / PanNuke), NuLite-H, TIAToolbox HoVer-Net
 *   • StarDist H&E (CoNIC 6-class), InstanSeg Brightfield H&E, CUCA (12-class TME)
 *   • HEST, GrandQC, and TiSAM (MegaMouse) whole-slide tissue segmenters
 *
 * Quick start with a remote SSH / Slurm GPU node:
 *   1. On the GPU node:  bash backend/start_server.sh   (or: sbatch backend/hpc/serve_slurm.sbatch)
 *   2. On your laptop:   ssh -N -L 8000:127.0.0.1:8000 user@gpu-node
 *   3. In QuPath:        Open a slide, draw/select one or more ROI annotations (or use Whole-Slide mode),
 *                        drag this script into QuPath (Automate → Script editor), and click Run.
 *
 * Headless / CLI batch usage (`QuPath script`):
 *   QuPath script -p project.qpproj qupath_bridge.groovy \
 *     -Dportal.headless=true -Dportal.url=http://127.0.0.1:8000 \
 *     -Dportal.key=YOUR_KEY -Dportal.model=cellvit_pp_uni -Dportal.scope=roi
 */

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import javafx.application.Platform
import javafx.collections.FXCollections
import javafx.geometry.Insets
import javafx.scene.control.*
import javafx.scene.layout.GridPane
import javafx.scene.layout.HBox
import javafx.scene.layout.Priority
import qupath.lib.gui.QuPathGUI
import qupath.lib.io.GsonTools
import qupath.lib.io.PathIO
import qupath.lib.objects.PathObject
import qupath.lib.regions.RegionRequest
import qupath.lib.scripting.QPEx

import javax.imageio.ImageIO
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import java.util.prefs.Preferences

// ── 0. Check active slide ───────────────────────────────────────────────────
def imageData = QPEx.getCurrentImageData()
if (imageData == null) {
    println "[Histology FM] Open an H&E slide or image in QuPath before running this script."
    if (QuPathGUI.getInstance() != null) {
        Platform.runLater {
            new Alert(Alert.AlertType.WARNING, "Please open an H&E image or whole-slide scan in QuPath first.").showAndWait()
        }
    }
    return
}

def server = imageData.getServer()
def hierarchy = imageData.getHierarchy()
def gson = GsonTools.getInstance()
def prefs = Preferences.userRoot().node("io/github/prazg/histology_fm_portal/qupath")
def http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build()

// Fallback catalogue if user opens dialog before probing server
def DEFAULT_MODELS = [
    [id: "cellvit_pp_uni", name: "CellViT++ (UNI / SAM-H) — 5+ cancer cell types", category: "cell", tasks: ["cell_tiles", "cell_wsi"], patch_size: 256, mag: 40, ready: null],
    [id: "cellvit_sam_h",  name: "CellViT-SAM-H (PanNuke) — 5 cancer cell types",  category: "cell", tasks: ["cell_tiles", "cell_wsi"], patch_size: 256, mag: 40, ready: null],
    [id: "cellvit_256",    name: "CellViT-256 (PanNuke) — 5 cancer cell types",    category: "cell", tasks: ["cell_tiles", "cell_wsi"], patch_size: 256, mag: 40, ready: null],
    [id: "hover_next",     name: "HoVer-NeXt (Lizard+ / PanNuke) — 7 TME classes", category: "cell", tasks: ["cell_tiles", "cell_wsi"], patch_size: 256, mag: 20, ready: null],
    [id: "nulite",         name: "NuLite-H (FastViT PanNuke) — fast 5-class",      category: "cell", tasks: ["cell_tiles", "cell_wsi"], patch_size: 256, mag: 40, ready: null],
    [id: "hover_net",      name: "HoVer-Net (TIAToolbox) — 5 cancer cell types",   category: "cell", tasks: ["cell_tiles", "cell_wsi"], patch_size: 256, mag: 40, ready: null],
    [id: "stardist_conic", name: "StarDist H&E (CoNIC) — 6 colon/TME classes",     category: "cell", tasks: ["cell_tiles", "cell_wsi"], patch_size: 256, mag: 20, ready: null],
    [id: "instanseg_he",   name: "InstanSeg Brightfield H&E — BSD-3 permissive",   category: "cell", tasks: ["cell_tiles", "cell_wsi"], patch_size: 256, mag: 20, ready: null],
    [id: "cuca",           name: "CUCA — 12 fine-grained Xenium TME cell types",   category: "cell", tasks: ["cell_tiles", "cell_wsi"], patch_size: 256, mag: 20, ready: null],
    [id: "seg:hest",       name: "HEST tissue segmenter (WSI contours)",           category: "seg",  tasks: ["segment_wsi"],            patch_size: 256, mag: 10, ready: null],
    [id: "seg:grandqc",    name: "GrandQC tissue segmenter (WSI contours)",        category: "seg",  tasks: ["segment_wsi"],            patch_size: 256, mag: 10, ready: null],
    [id: "tisam_megamouse",name: "TiSAM MegaMouse (52 mouse compartments)",        category: "seg",  tasks: ["segment_wsi"],            patch_size: 256, mag: 10, ready: null],
]

// ── 1. HTTP helpers ─────────────────────────────────────────────────────────
def cleanUrl = { String u -> (u ?: "http://127.0.0.1:8000").trim().replaceAll(/\/+$/, "") }

def apiGetJson = { String baseUrl, String path, String key ->
    def reqB = HttpRequest.newBuilder()
        .uri(URI.create(cleanUrl(baseUrl) + path))
        .timeout(Duration.ofSeconds(20))
        .GET()
    if (key) reqB.header("X-Portal-Key", key)
    def resp = http.send(reqB.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
    if (resp.statusCode() >= 400) {
        throw new RuntimeException("HTTP ${resp.statusCode()} from ${path}: ${resp.body()}")
    }
    return gson.fromJson(resp.body(), JsonObject.class)
}

def apiGetBytes = { String baseUrl, String path, String key ->
    def reqB = HttpRequest.newBuilder()
        .uri(URI.create(cleanUrl(baseUrl) + path))
        .timeout(Duration.ofSeconds(120))
        .GET()
    if (key) reqB.header("X-Portal-Key", key)
    def resp = http.send(reqB.build(), HttpResponse.BodyHandlers.ofByteArray())
    if (resp.statusCode() >= 400) {
        throw new RuntimeException("HTTP ${resp.statusCode()} downloading ${path}")
    }
    return resp.body()
}

def buildMultipart = { String boundary, Map<String, String> fields, List<Map> files ->
    def out = new ByteArrayOutputStream()
    def crlf = "\r\n".getBytes(StandardCharsets.UTF_8)
    fields.each { k, v ->
        if (v == null) return
        out.write("--${boundary}\r\n".getBytes(StandardCharsets.UTF_8))
        out.write("Content-Disposition: form-data; name=\"${k}\"\r\n\r\n".getBytes(StandardCharsets.UTF_8))
        out.write(v.getBytes(StandardCharsets.UTF_8))
        out.write(crlf)
    }
    files.each { f ->
        out.write("--${boundary}\r\n".getBytes(StandardCharsets.UTF_8))
        out.write("Content-Disposition: form-data; name=\"${f.field}\"; filename=\"${f.filename}\"\r\n".getBytes(StandardCharsets.UTF_8))
        out.write("Content-Type: ${f.contentType}\r\n\r\n".getBytes(StandardCharsets.UTF_8))
        out.write((byte[]) f.bytes)
        out.write(crlf)
    }
    out.write("--${boundary}--\r\n".getBytes(StandardCharsets.UTF_8))
    return out.toByteArray()
}

def fetchServerModels = { String baseUrl, String key ->
    def j = apiGetJson(baseUrl, "/api/qupath/models", key)
    def list = []
    j.getAsJsonArray("models").each { JsonElement el ->
        def o = el.getAsJsonObject()
        def tasks = []
        o.getAsJsonArray("tasks").each { tasks << it.getAsString() }
        list << [
            id        : o.get("id").getAsString(),
            name      : o.get("name").getAsString(),
            category  : o.get("category").getAsString(),
            tasks     : tasks,
            patch_size: o.get("patch_size").getAsInt(),
            mag       : o.get("mag").getAsInt(),
            ready     : o.get("ready").getAsBoolean(),
            reason    : o.get("reason").getAsString(),
        ]
    }
    def roots = []
    if (j.has("wsi_roots") && j.get("wsi_roots").isJsonArray()) {
        j.getAsJsonArray("wsi_roots").each { roots << it.getAsString() }
    }
    return [
        mock     : j.get("mock").getAsBoolean(),
        device   : j.get("device").getAsString(),
        wsi_roots: roots,
        models   : list,
    ]
}

// Guess slide file name for server-side WSI path convenience
def slideName = server.getMetadata().getName() ?: "slide.svs"
slideName = slideName.replaceAll(/\s*\[.*\]$/, "")
def selectedAnnotations = hierarchy.getSelectionModel().getSelectedObjects().findAll { it.isAnnotation() && it.getROI() != null }
def allAnnotations = hierarchy.getAnnotationObjects().findAll { it.getROI() != null }

// ── 2. Configuration (Interactive JavaFX dialog or Headless -Dportal.*) ─────
Map config = null
boolean headless = Boolean.parseBoolean(System.getProperty("portal.headless", "false")) || QuPathGUI.getInstance() == null

if (headless) {
    def modelId = System.getProperty("portal.model", prefs.get("model", "cellvit_pp_uni"))
    def found = DEFAULT_MODELS.find { it.id == modelId } ?: DEFAULT_MODELS[0]
    config = [
        url       : System.getProperty("portal.url", prefs.get("url", "http://127.0.0.1:8000")),
        key       : System.getProperty("portal.key", prefs.get("key", "")),
        hf        : System.getProperty("portal.hf", ""),
        model     : found,
        scope     : System.getProperty("portal.scope", selectedAnnotations ? "roi_selected" : (allAnnotations ? "roi_all" : "wsi_path")),
        wsiPath   : System.getProperty("portal.wsi_path", prefs.get("wsi_path", "")),
        maxTiles  : Integer.parseInt(System.getProperty("portal.max_tiles", "256")),
        clearOld  : Boolean.parseBoolean(System.getProperty("portal.clear_existing", "true")),
    ]
} else {
    def latch = new CountDownLatch(1)
    def ref = new AtomicReference<Map>(null)

    def showDialog = {
        def dlg = new Dialog<Map>()
        dlg.initOwner(QuPathGUI.getInstance().getStage())
        dlg.setTitle("Histology FM Portal — QuPath + SSH GPU Bridge")
        dlg.setHeaderText("Run open-weight cancer cell-phenotyping or segmentation models via local or SSH-tunneled server")

        def runBtnType = new ButtonType("Run on Server", ButtonBar.ButtonData.OK_DONE)
        dlg.getDialogPane().getButtonTypes().addAll(runBtnType, ButtonType.CANCEL)

        def grid = new GridPane()
        grid.setHgap(10)
        grid.setVgap(9)
        grid.setPadding(new Insets(14, 16, 10, 16))
        grid.setPrefWidth(640)

        def tfUrl = new TextField(prefs.get("url", "http://127.0.0.1:8000"))
        HBox.setHgrow(tfUrl, Priority.ALWAYS)
        def pfKey = new PasswordField()
        pfKey.setText(prefs.get("key", ""))
        pfKey.setPromptText("portal_key from backend/config.yaml (blank if unset)")
        def pfHf = new PasswordField()
        pfHf.setPromptText("Optional hf_... token (only if server isn't logged in)")

        def lblStatus = new Label("Tip: for a remote GPU node, run  ssh -N -L 8000:127.0.0.1:8000 user@gpu-node  first.")
        lblStatus.setWrapText(true)
        lblStatus.setStyle("-fx-font-size: 11.5px; -fx-text-fill: #666666;")

        List<Map> currentModels = new ArrayList<>(DEFAULT_MODELS)
        def cbModel = new ComboBox<String>()
        cbModel.setMaxWidth(Double.MAX_VALUE)

        def formatModelLabel = { Map m ->
            def st = m.ready == true ? "[READY] " : (m.ready == false ? "[SETUP] " : "")
            return "${st}${m.name} (${m.mag}x)"
        }
        def populateModels = { String keepId ->
            def labels = currentModels.collect { formatModelLabel(it) }
            cbModel.setItems(FXCollections.observableArrayList(labels))
            int idx = currentModels.findIndexOf { it.id == keepId }
            cbModel.getSelectionModel().select(idx >= 0 ? idx : 0)
        }
        populateModels(prefs.get("model", "cellvit_pp_uni"))

        def scopeOptions = [
            "Selected ROI annotation(s) — upload cropped tiles (${selectedAnnotations.size()} selected)",
            "All ROI annotations on slide — upload cropped tiles (${allAnnotations.size()} total)",
            "Whole slide on server — send remote wsi_path (0 MB upload)",
        ]
        def cbScope = new ComboBox<String>(FXCollections.observableArrayList(scopeOptions))
        cbScope.setMaxWidth(Double.MAX_VALUE)
        cbScope.getSelectionModel().select(selectedAnnotations ? 0 : (allAnnotations ? 1 : 2))

        def tfWsiPath = new TextField(prefs.get("wsi_path", "/data/wsi/${slideName}"))
        tfWsiPath.setPromptText("/data/wsi/TCGA-06-0125.svs (must be inside allowed_wsi_roots on server)")

        def spMaxTiles = new Spinner<Integer>(4, 2000, prefs.getInt("max_tiles", 256), 16)
        spMaxTiles.setEditable(true)
        def chkClear = new CheckBox("Clear existing detections inside target ROI(s) before importing")
        chkClear.setSelected(prefs.getBoolean("clear_old", true))

        def syncFields = {
            int sIdx = cbScope.getSelectionModel().getSelectedIndex()
            boolean isWsi = (sIdx == 2)
            tfWsiPath.setDisable(!isWsi)
            spMaxTiles.setDisable(isWsi)
        }
        cbScope.setOnAction { syncFields() }
        syncFields()

        def btnProbe = new Button("Connect / Refresh")
        btnProbe.setOnAction {
            btnProbe.setDisable(true)
            lblStatus.setText("Connecting to ${tfUrl.getText()}…")
            Thread.start {
                try {
                    def info = fetchServerModels(tfUrl.getText(), pfKey.getText().trim())
                    def readyCount = info.models.count { it.ready }
                    Platform.runLater {
                        def selIdx = Math.max(0, cbModel.getSelectionModel().getSelectedIndex())
                        def prevId = currentModels[selIdx].id
                        currentModels.clear()
                        currentModels.addAll(info.models)
                        populateModels(prevId)
                        if (info.wsi_roots && (!tfWsiPath.getText() || tfWsiPath.getText().startsWith("/data/wsi/"))) {
                            def root = info.wsi_roots[0].replaceAll(/[\\\/]+$/, "")
                            tfWsiPath.setText("${root}/${slideName}")
                        }
                        def modeLbl = info.mock ? "MOCK mode (synthetic)" : "Real GPU/CPU (${info.device})"
                        lblStatus.setStyle("-fx-font-size: 11.5px; -fx-text-fill: #1f7a53;")
                        lblStatus.setText("Connected: ${modeLbl} · ${readyCount}/${info.models.size()} QuPath models ready.")
                        btnProbe.setDisable(false)
                    }
                } catch (Exception ex) {
                    Platform.runLater {
                        lblStatus.setStyle("-fx-font-size: 11.5px; -fx-text-fill: #b3262f;")
                        lblStatus.setText("Connection failed: ${ex.getMessage()}")
                        btnProbe.setDisable(false)
                    }
                }
            }
        }

        int r = 0
        def urlRow = new HBox(8, tfUrl, btnProbe)
        grid.add(new Label("Backend URL:"), 0, r); grid.add(urlRow, 1, r++)
        grid.add(new Label("Portal key:"), 0, r); grid.add(pfKey, 1, r++)
        grid.add(new Label("HF token:"), 0, r); grid.add(pfHf, 1, r++)
        grid.add(new Label(""), 0, r); grid.add(lblStatus, 1, r++)
        grid.add(new Label("Model:"), 0, r); grid.add(cbModel, 1, r++)
        grid.add(new Label("Run scope:"), 0, r); grid.add(cbScope, 1, r++)
        grid.add(new Label("Server WSI path:"), 0, r); grid.add(tfWsiPath, 1, r++)
        grid.add(new Label("Max ROI tiles:"), 0, r); grid.add(spMaxTiles, 1, r++)
        grid.add(new Label(""), 0, r); grid.add(chkClear, 1, r++)

        dlg.getDialogPane().setContent(grid)
        dlg.setResultConverter { ButtonType bt ->
            if (bt != runBtnType) return null
            int mIdx = Math.max(0, cbModel.getSelectionModel().getSelectedIndex())
            int sIdx = cbScope.getSelectionModel().getSelectedIndex()
            return [
                url     : tfUrl.getText().trim(),
                key     : pfKey.getText().trim(),
                hf      : pfHf.getText().trim(),
                model   : currentModels[mIdx],
                scope   : sIdx == 0 ? "roi_selected" : (sIdx == 1 ? "roi_all" : "wsi_path"),
                wsiPath : tfWsiPath.getText().trim(),
                maxTiles: spMaxTiles.getValue(),
                clearOld: chkClear.isSelected(),
            ]
        }

        // Auto-probe server silently on dialog open
        btnProbe.fire()

        def opt = dlg.showAndWait()
        if (opt.isPresent()) ref.set(opt.get())
        latch.countDown()
    }

    if (Platform.isFxApplicationThread()) showDialog()
    else Platform.runLater(showDialog)
    latch.await()
    config = ref.get()
    if (config == null) {
        println "[Histology FM] Cancelled."
        return
    }

    prefs.put("url", config.url)
    prefs.put("key", config.key)
    prefs.put("model", config.model.id)
    prefs.put("wsi_path", config.wsiPath)
    prefs.putInt("max_tiles", (int) config.maxTiles)
    prefs.putBoolean("clear_old", (boolean) config.clearOld)
}

// ── 3. Prepare job inputs (ROI tiles or server WSI path) ────────────────────
def model = config.model
String baseUrl = cleanUrl(config.url)
String portalKey = config.key
String task = null
Map paramsMap = [:]
List<Map> uploadFiles = []
List<PathObject> targetAnnotations = []

def cal = server.getPixelCalibration()
double slideMpp = cal.hasPixelSizeMicrons() ? cal.getAveragedPixelSizeMicrons() : Double.NaN
if (!Double.isNaN(slideMpp) && slideMpp > 0) {
    paramsMap["mpp"] = Math.round(slideMpp * 10000d) / 10000d
}

if (config.scope == "wsi_path") {
    task = model.tasks.contains("cell_wsi") ? "cell_wsi" : "segment_wsi"
    if (!config.wsiPath) {
        throw new IllegalArgumentException("Server WSI path is required for Whole-Slide mode.")
    }
    println "[Histology FM] Submitting remote WSI job: model=${model.id}, task=${task}, wsi_path=${config.wsiPath}"
} else {
    if (!model.tasks.contains("cell_tiles")) {
        throw new IllegalArgumentException("${model.name} only supports whole-slide tasks (${model.tasks}); choose 'Whole slide on server' or pick a cell-phenotyping model.")
    }
    task = "cell_tiles"
    targetAnnotations = (config.scope == "roi_selected") ? selectedAnnotations : allAnnotations
    if (targetAnnotations.isEmpty()) {
        throw new IllegalArgumentException("No ROI annotations found for '${config.scope}'. Draw & select an annotation in QuPath first, or switch to 'Whole slide on server'.")
    }

    int patchPx = (model.patch_size ?: 256) as int
    int targetMag = (model.mag ?: 20) as int
    double targetMpp = 10.0d / targetMag
    double downsample = 1.0d
    if (!Double.isNaN(slideMpp) && slideMpp > 0) {
        downsample = Math.max(1.0d, targetMpp / slideMpp)
    } else if (!Double.isNaN(server.getMetadata().getMagnification()) && server.getMetadata().getMagnification() > 0) {
        downsample = Math.max(1.0d, server.getMetadata().getMagnification() / targetMag)
    }
    int step0 = Math.max(patchPx, (int) Math.round(patchPx * downsample))

    List<List<Double>> tileOrigins = []
    int maxTiles = (config.maxTiles ?: 256) as int

    for (PathObject ann : targetAnnotations) {
        def roi = ann.getROI()
        int bx = Math.max(0, (int) Math.floor(roi.getBoundsX()))
        int by = Math.max(0, (int) Math.floor(roi.getBoundsY()))
        int bw = Math.min(server.getWidth() - bx, (int) Math.ceil(roi.getBoundsWidth()))
        int bh = Math.min(server.getHeight() - by, (int) Math.ceil(roi.getBoundsHeight()))

        for (int y0 = by; y0 < by + bh; y0 += step0) {
            for (int x0 = bx; x0 < bx + bw; x0 += step0) {
                if (uploadFiles.size() >= maxTiles) break
                int w0 = Math.min(step0, server.getWidth() - x0)
                int h0 = Math.min(step0, server.getHeight() - y0)
                if (w0 < 16 || h0 < 16) continue

                // Check if tile centre or any quarter-point falls inside the ROI polygon
                double cx = x0 + w0 * 0.5d, cy = y0 + h0 * 0.5d
                boolean inside = roi.contains(cx, cy) ||
                    roi.contains(x0 + w0 * 0.25d, y0 + h0 * 0.25d) ||
                    roi.contains(x0 + w0 * 0.75d, y0 + h0 * 0.25d) ||
                    roi.contains(x0 + w0 * 0.25d, y0 + h0 * 0.75d) ||
                    roi.contains(x0 + w0 * 0.75d, y0 + h0 * 0.75d)
                if (!inside && (bw > step0 || bh > step0)) continue

                double reqDs = Math.max(1.0d, Math.min(w0, h0) / (double) patchPx)
                def req = RegionRequest.createInstance(server.getPath(), reqDs, x0, y0, w0, h0)
                BufferedImage raw = server.readBufferedImage(req)
                if (raw == null) continue

                BufferedImage tileImg = new BufferedImage(patchPx, patchPx, BufferedImage.TYPE_INT_RGB)
                Graphics2D g2 = tileImg.createGraphics()
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                g2.drawImage(raw, 0, 0, patchPx, patchPx, null)
                g2.dispose()

                def pngOut = new ByteArrayOutputStream()
                ImageIO.write(tileImg, "PNG", pngOut)
                int idx = uploadFiles.size()
                uploadFiles << [
                    field      : "tiles",
                    filename   : String.format("roi_tile_%04d_x%d_y%d.png", idx, x0, y0),
                    contentType: "image/png",
                    bytes      : pngOut.toByteArray(),
                ]
                tileOrigins << [
                    (double) x0,
                    (double) y0,
                    w0 / (double) patchPx,
                    h0 / (double) patchPx,
                ]
            }
            if (uploadFiles.size() >= maxTiles) break
        }
        if (uploadFiles.size() >= maxTiles) {
            println "[Histology FM] Reached max_tiles=${maxTiles}; raise 'Max ROI tiles' in the dialog for larger regions."
            break
        }
    }

    if (uploadFiles.isEmpty()) {
        throw new IllegalStateException("Selected ROI produced 0 tiles; draw a larger ROI (>= 32 px).")
    }
    paramsMap["tile_origins"] = tileOrigins
    println "[Histology FM] Cropped ${uploadFiles.size()} tile(s) at ~${targetMag}x (step=${step0} level-0 px) — uploading to ${baseUrl}…"
}

// ── 4. Submit job & poll until finished ─────────────────────────────────────
String boundary = "----HistologyFMPortalQuPath" + UUID.randomUUID().toString().replace("-", "")
Map<String, String> formFields = [
    model_id: (String) model.id,
    task    : task,
    params  : gson.toJson(paramsMap),
]
if (config.scope == "wsi_path") {
    formFields["wsi_path"] = (String) config.wsiPath
}

byte[] bodyBytes = buildMultipart(boundary, formFields, uploadFiles)
def postB = HttpRequest.newBuilder()
    .uri(URI.create(baseUrl + "/api/jobs"))
    .timeout(Duration.ofSeconds(180))
    .header("Content-Type", "multipart/form-data; boundary=${boundary}")
    .POST(HttpRequest.BodyPublishers.ofByteArray(bodyBytes))
if (portalKey) postB.header("X-Portal-Key", portalKey)
if (config.hf) postB.header("X-HF-Token", (String) config.hf)

def submitResp = http.send(postB.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
if (submitResp.statusCode() >= 400) {
    throw new RuntimeException("Job submission failed (HTTP ${submitResp.statusCode()}): ${submitResp.body()}")
}
String jobId = gson.fromJson(submitResp.body(), JsonObject.class).get("id").getAsString()
println "[Histology FM] Job queued: ${jobId}"

JsonObject jobJson = null
String lastStage = ""
long t0 = System.currentTimeMillis()
while (true) {
    Thread.sleep(1000)
    jobJson = apiGetJson(baseUrl, "/api/jobs/${jobId}", portalKey)
    String status = jobJson.get("status").getAsString()
    double prog = jobJson.has("progress") && !jobJson.get("progress").isJsonNull() ? jobJson.get("progress").getAsDouble() : 0d
    String stage = jobJson.has("stage") && !jobJson.get("stage").isJsonNull() ? jobJson.get("stage").getAsString() : status
    String line = String.format("%s (%d%%)", stage, (int) Math.round(prog * 100d))
    if (line != lastStage) {
        println "[Histology FM]   ${line}"
        lastStage = line
    }
    if (status == "done") break
    if (status == "error") {
        String err = jobJson.has("error") && !jobJson.get("error").isJsonNull() ? jobJson.get("error").getAsString() : "Unknown server error"
        throw new RuntimeException("Remote GPU job failed: ${err}")
    }
    if (System.currentTimeMillis() - t0 > 3600_000L) {
        throw new RuntimeException("Timed out after 60 minutes waiting for job ${jobId}.")
    }
}

// ── 5. Download GeoJSON & import PathCellObject / tissue contours ───────────
JsonObject resObj = jobJson.getAsJsonObject("result")
boolean isMock = resObj.has("mock") && resObj.get("mock").getAsBoolean()
String geoName = "cells.geojson"
if (resObj.has("files") && resObj.get("files").isJsonArray()) {
    resObj.getAsJsonArray("files").each { JsonElement el ->
        def fn = el.getAsJsonObject().get("name").getAsString()
        if (fn.endsWith(".geojson")) geoName = fn
    }
}

String encName = URLEncoder.encode(geoName, StandardCharsets.UTF_8)
byte[] geoBytes = apiGetBytes(baseUrl, "/api/jobs/${jobId}/files/${encName}", portalKey)

Path tmpGeo = Files.createTempFile("histology_fm_${jobId}_", ".geojson")
List<PathObject> imported = []
try {
    Files.write(tmpGeo, geoBytes)
    try {
        imported = new ArrayList<>(PathIO.readObjects(tmpGeo))
    } catch (MissingMethodException ignored) {
        imported = new ArrayList<>(PathIO.readObjects(tmpGeo.toFile()))
    }
} finally {
    Files.deleteIfExists(tmpGeo)
}

int importedCount = 0
if (!targetAnnotations.isEmpty() && task == "cell_tiles") {
    if (config.clearOld) {
        targetAnnotations.each { it.clearChildObjects() }
    }
    for (PathObject det : imported) {
        if (det.getROI() == null) continue
        double cx = det.getROI().getCentroidX()
        double cy = det.getROI().getCentroidY()
        PathObject parent = targetAnnotations.find { it.getROI().contains(cx, cy) }
        if (parent != null) {
            parent.addChildObject(det)
            importedCount++
        }
    }
    hierarchy.fireHierarchyChangedEvent(this)
} else {
    if (config.clearOld && task == "cell_wsi") {
        def oldCells = new ArrayList<>(hierarchy.getCellObjects())
        if (!oldCells.isEmpty()) hierarchy.removeObjects(oldCells, true)
    }
    hierarchy.addObjects(imported)
    hierarchy.resolveHierarchy()
    hierarchy.fireHierarchyChangedEvent(this)
    importedCount = imported.size()
}

String mockNote = isMock ? " [SERVER IN MOCK MODE — SYNTHETIC DEMO CELLS]" : ""
String doneMsg = "Imported ${importedCount} object(s) from ${model.name} (job ${jobId})${mockNote}."
println "[Histology FM] ✓ ${doneMsg}"

if (!headless && QuPathGUI.getInstance() != null) {
    Platform.runLater {
        def alert = new Alert(isMock ? Alert.AlertType.WARNING : Alert.AlertType.INFORMATION)
        alert.initOwner(QuPathGUI.getInstance().getStage())
        alert.setTitle("Histology FM Portal — Complete")
        alert.setHeaderText("${model.name} finished")
        alert.setContentText(doneMsg)
        alert.show()
    }
}
