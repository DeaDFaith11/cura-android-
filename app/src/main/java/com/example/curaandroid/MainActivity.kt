package com.example.curaandroid

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

data class ExpertField(
    val key: String,
    val labelRes: Int,
    val default: String,
    val numeric: Boolean,
    val options: List<String>? = null
)

class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private var profiles: MutableList<CuraProfile> = mutableListOf()
    private var activeProfile: CuraProfile = ProfileManager.builtIn()
    private var suppressProfileListener = false

    private val settingsFields = LinkedHashMap<String, EditText>()
    private val expertFields = LinkedHashMap<String, EditText>()
    private val expertSpinners = LinkedHashMap<String, Spinner>()
    private val machineFields = LinkedHashMap<String, EditText>()
    private val machineChecks = LinkedHashMap<String, CheckBox>()
    private val machineSpinners = LinkedHashMap<String, Spinner>()

    private var modelFile: File? = null
    private var gcodeFile: File? = null
    /** Incremented when a new model is loaded so a stale slice cannot overwrite status. */
    private var sliceGeneration = 0
    private var sliceRunning = false
    private var previewGeneration = 0
    private var autoPrint = false
    private var lastStage = "start"
    private var activeTab = 0

    private lateinit var tabButtons: Array<Button>
    private lateinit var tabContainer: FrameLayout
    private lateinit var prepareTab: ScrollView
    private lateinit var previewTab: ScrollView
    private lateinit var monitorTab: ScrollView

    private lateinit var modelInfo: TextView
    private lateinit var objectInfo: TextView
    private var currentMesh: MeshPreview? = null
    private lateinit var modelPreview: StlPreviewView
    private lateinit var profileSpinner: Spinner
    private lateinit var profileAdapter: ArrayAdapter<String>
    private lateinit var profileHint: TextView

    private lateinit var progressBar: ProgressBar
    private lateinit var stageText: TextView
    private lateinit var status: TextView
    private lateinit var stats: TextView
    private lateinit var sliceButton: Button

    private lateinit var gcodePreview: GcodePreviewView
    private lateinit var previewLayerSeek: SeekBar
    private lateinit var previewInfo: TextView

    private lateinit var printerTypeSpinner: Spinner
    private lateinit var printerUrl: EditText
    private lateinit var printerKey: EditText
    private lateinit var remoteName: EditText
    private lateinit var startPrintCheck: CheckBox
    private lateinit var printerStatus: TextView
    private lateinit var sendStatus: TextView
    private var printerPollHandler: android.os.Handler? = null
    private var printerPollRunnable: Runnable? = null

    private val expertDefinitions = listOf(
        ExpertField("layer_height_0", R.string.expert_initial_layer, "0.2", true),
        ExpertField("wall_line_width_0", R.string.expert_wall_width, "0.4", true),
        ExpertField("top_layers", R.string.expert_top_layers, "3", true),
        ExpertField("bottom_layers", R.string.expert_bottom_layers, "3", true),
        ExpertField("top_thickness", R.string.expert_top_thickness, "0.8", true),
        ExpertField("bottom_thickness", R.string.expert_bottom_thickness, "0.8", true),
        ExpertField("infill_pattern", R.string.expert_infill_pattern, "grid", false,
            listOf("lines", "grid", "triangles", "gyroid", "zigzag", "concentric")),
        ExpertField("support_enable", R.string.expert_support, "false", false,
            listOf("false", "true")),
        ExpertField("support_type", R.string.expert_support_type, "everywhere", false,
            listOf("everywhere", "buildplate", "none")),
        ExpertField("adhesion_type", R.string.expert_adhesion, "skirt", false,
            listOf("none", "skirt", "brim", "raft")),
        ExpertField("retraction_enable", R.string.expert_retraction, "true", false,
            listOf("true", "false")),
        ExpertField("retraction_distance", R.string.expert_retraction_distance, "5", true),
        ExpertField("speed_travel", R.string.expert_speed_travel, "120", true),
        ExpertField("speed_wall", R.string.expert_speed_wall, "40", true),
        ExpertField("cool_fan_enabled", R.string.expert_fan, "true", false,
            listOf("true", "false")),
        ExpertField("material_flow", R.string.expert_flow, "100", true),
        ExpertField("nozzle_size", R.string.expert_nozzle_size, "0.4", true),
        ExpertField("material_diameter", R.string.expert_filament, "1.75", true),
        ExpertField("machine_width", R.string.expert_machine_width, "220", true),
        ExpertField("machine_depth", R.string.expert_machine_depth, "220", true),
        ExpertField("machine_height", R.string.expert_machine_height, "250", true)
    )

    companion object {
        private const val REQUEST_PICK_MODEL = 1001
        private const val REQUEST_PICK_PROFILE = 1002
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("cura_mobile", Context.MODE_PRIVATE)
        copyDefinitions()
        profiles = ProfileManager.load(File(filesDir, "profiles")).toMutableList()
        activeProfile = profiles.first()
        setContentView(buildUi())
        applyBedSize()
        if (!prefs.getBoolean("setup_done", false)) showPrinterSetup()
        restoreLastProfile()
        restoreCachedFiles()
        status.text = getString(R.string.engine, getString(R.string.engine_version))
        handleExtras(intent)
    }

    override fun onNewIntent(newIntent: Intent) {
        super.onNewIntent(newIntent)
        setIntent(newIntent)
        handleExtras(newIntent)
    }

    override fun onPause() {
        saveUiState()
        super.onPause()
    }

    override fun onDestroy() {
        stopPrinterPolling()
        super.onDestroy()
    }

    private fun handleExtras(source: Intent) {
        source.getStringExtra("printer_url")?.let { printerUrl.setText(it) }
        source.getStringExtra("printer_type")?.let {
            if (it.equals("klipper", ignoreCase = true)) printerTypeSpinner.setSelection(1)
        }
        source.getStringExtra("api_key")?.let { printerKey.setText(it) }
        source.getStringExtra("start_gcode")?.let { machineFields["start_gcode"]?.setText(it) }
        source.getStringExtra("end_gcode")?.let { machineFields["end_gcode"]?.setText(it) }
        autoPrint = source.getBooleanExtra("auto_print", false)
        source.getStringExtra("profile_path")?.let { path ->
            val file = File(path)
            if (file.exists()) handlePickedProfile(Uri.fromFile(file))
        }
        source.getStringExtra("stl_path")?.let { path ->
            val sourceFile = File(path)
            if (sourceFile.exists()) {
                clearAppCache()
                try {
                    val raw = if (ThreeMfParser.is3mf(sourceFile)) ThreeMfParser.parse(sourceFile)
                    else StlParser.parse(sourceFile)
                    val mesh = StlParser.centerOnBed(raw)
                    val target = File(filesDir, "model.stl")
                    ThreeMfParser.writeStl(mesh, target)
                    modelFile = target
                    gcodeFile = null
                    sliceGeneration++
                    if (!sliceRunning) File(filesDir, "output.gcode").delete()
                    previewGeneration++
                    gcodePreview.setData(GcodePreviewData(FloatArray(0), IntArray(0), FloatArray(0), 0,
                        0f, 1f, 0f, 1f, 0f, 1f))
                    previewInfo.text = ""
                    modelInfo.text = getString(R.string.model_loaded, sourceFile.name)
                    currentMesh = mesh
                    modelPreview.setMesh(mesh)
                    updateObjectInfo(mesh)
                    startSlice()
                } catch (e: Exception) {
                    status.text = getString(R.string.error_read_model, e.message ?: "")
                }
            }
        }
        source.replaceExtras(Bundle())
    }

    private fun bedWidth() = (machineFields["width"]?.text?.toString()?.toFloatOrNull()
        ?: pref("machine.width", pref("printer.width", "220")).toFloatOrNull()) ?: 220f
    private fun bedDepth() = (machineFields["depth"]?.text?.toString()?.toFloatOrNull()
        ?: pref("machine.depth", pref("printer.depth", "220")).toFloatOrNull()) ?: 220f
    private fun bedHeight() = (machineFields["height"]?.text?.toString()?.toFloatOrNull()
        ?: pref("machine.height", pref("printer.height", "250")).toFloatOrNull()) ?: 250f
    private fun centerIsZero() = machineChecks["center"]?.isChecked == true

    /** Start every model from a clean cache state. */
    private fun clearAppCache() {
        cacheDir.deleteRecursively()
        codeCacheDir.deleteRecursively()
        cacheDir.mkdirs()
        codeCacheDir.mkdirs()
    }

    private fun applyBedSize() {
        modelPreview.bedWidth = bedWidth()
        modelPreview.bedDepth = bedDepth()
        modelPreview.bedHeight = bedHeight()
        modelPreview.invalidate()
        if (::gcodePreview.isInitialized) {
            gcodePreview.bedWidth = bedWidth()
            gcodePreview.bedDepth = bedDepth()
            gcodePreview.centerIsZero = centerIsZero()
            gcodePreview.invalidate()
        }
    }

    private fun showPrinterSetup() {
        val w = EditText(this).apply { setText(pref("printer.width", "220")); inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL }
        val d = EditText(this).apply { setText(pref("printer.depth", "220")); inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL }
        val h = EditText(this).apply { setText(pref("printer.height", "250")); inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 16, 40, 8)
            addView(TextView(this@MainActivity).apply { text = getString(R.string.setup_width) })
            addView(w)
            addView(TextView(this@MainActivity).apply { text = getString(R.string.setup_depth) })
            addView(d)
            addView(TextView(this@MainActivity).apply { text = getString(R.string.setup_height) })
            addView(h)
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.setup_title))
            .setMessage(getString(R.string.setup_message))
            .setView(panel)
            .setPositiveButton(getString(R.string.save)) { _, _ ->
                prefs.edit()
                    .putString("printer.width", w.text.toString().ifEmpty { "220" })
                    .putString("printer.depth", d.text.toString().ifEmpty { "220" })
                    .putString("printer.height", h.text.toString().ifEmpty { "250" })
                    .putString("machine.width", w.text.toString().ifEmpty { "220" })
                    .putString("machine.depth", d.text.toString().ifEmpty { "220" })
                    .putString("machine.height", h.text.toString().ifEmpty { "250" })
                    .putBoolean("setup_done", true)
                    .apply()
                applyBedSize()
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun updateObjectInfo(mesh: MeshPreview) {
        objectInfo.text = getString(
            R.string.object_info,
            modelFile?.name ?: "model.stl",
            mesh.max[0] - mesh.min[0], mesh.max[1] - mesh.min[1], mesh.max[2] - mesh.min[2],
            modelPreview.offsetX, modelPreview.offsetY, modelPreview.offsetZ
        )
    }

    private fun restoreCachedFiles() {
        val cachedModel = File(filesDir, "model.stl")
        if (cachedModel.exists() && cachedModel.length() > 0) {
            modelFile = cachedModel
            modelInfo.text = getString(R.string.model_loaded, cachedModel.name)
            try {
                currentMesh = StlParser.parse(cachedModel)
                modelPreview.setMesh(currentMesh)
                currentMesh?.let { updateObjectInfo(it) }
            } catch (_: Exception) {
            }
        }
        val cachedGcode = File(filesDir, "output.gcode")
        if (cachedGcode.exists() && cachedGcode.length() > 0) {
            gcodeFile = cachedGcode
            loadGcodePreviews(cachedGcode)
        }
    }

    private fun loadGcodePreviews(file: File) {
        val generation = ++previewGeneration
        Thread {
            val data = GcodeParser.parse(file)
            runOnUiThread {
                if (generation != previewGeneration) return@runOnUiThread
                gcodePreview.setData(data)
                previewLayerSeek.max = (data.layers - 1).coerceAtLeast(0)
                previewLayerSeek.progress = previewLayerSeek.max
                val supports = data.colors.count { it == PreviewColors.SUPPORT }
                val skirt = data.colors.count { it == PreviewColors.SKIRT }
                previewInfo.text = getString(
                    R.string.preview_counts, data.layers, data.colors.size, supports, skirt
                )
            }
        }.start()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        when (requestCode) {
            REQUEST_PICK_MODEL -> handlePickedModel(data.data!!)
            REQUEST_PICK_PROFILE -> handlePickedProfile(data.data!!)
        }
    }

    private fun handlePickedModel(uri: Uri) {
        val target = File(filesDir, "model.stl")
        clearAppCache()
        try {
            val incoming = File(filesDir, "incoming_model")
            contentResolver.openInputStream(uri).use { input ->
                FileOutputStream(incoming).use { output -> input?.copyTo(output) }
            }
            val raw = if (ThreeMfParser.is3mf(incoming)) ThreeMfParser.parse(incoming)
            else StlParser.parse(incoming)
            val mesh = StlParser.centerOnBed(raw)
            ThreeMfParser.writeStl(mesh, target)
            incoming.delete()
            val name = displayName(uri) ?: "model.stl"
            modelFile = target
            gcodeFile = null
            sliceGeneration++
            modelInfo.text = getString(R.string.model_loaded, name)
            status.text = getString(R.string.model_loaded, name)
            currentMesh = mesh
            modelPreview.setMesh(mesh)
            modelPreview.setSupportOverlay(null)
            updateObjectInfo(mesh)
            previewGeneration++
            gcodePreview.setData(GcodePreviewData(FloatArray(0), IntArray(0), FloatArray(0), 0,
                0f, 1f, 0f, 1f, 0f, 1f))
            if (!sliceRunning) File(filesDir, "output.gcode").delete()
            previewInfo.text = ""
            previewLayerSeek.max = 0
            previewLayerSeek.progress = 0
            progressBar.progress = 0
            stageText.text = ""
            stats.text = ""
        } catch (e: Exception) {
            status.text = getString(R.string.error_read_model, e.message ?: "")
        }
    }

    private fun handlePickedProfile(uri: Uri) {
        val originalName = (displayName(uri) ?: "profile")
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
        val temporary = File(filesDir, "incoming_$originalName")
        try {
            contentResolver.openInputStream(uri).use { input ->
                FileOutputStream(temporary).use { output -> input?.copyTo(output) }
            }
            val profile = ProfileManager.store(File(filesDir, "profiles"), temporary, originalName)
            temporary.delete()
            val index = ProfileManager.load(File(filesDir, "profiles"))
                .indexOfFirst { it.file?.absolutePath == profile.file?.absolutePath }
            refreshProfiles(index.coerceAtLeast(0))
            status.text = getString(R.string.profile_imported, profile.name, profile.settings.size)
        } catch (e: Exception) {
            status.text = getString(R.string.profile_import_error, e.message ?: "")
        }
    }

    private fun buildUi(): View {
        val statusBarHeight = resources.getIdentifier("status_bar_height", "dimen", "android")
            .takeIf { it > 0 }?.let { resources.getDimensionPixelSize(it) } ?: 0

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.app_background)
            setPadding(0, statusBarHeight, 0, 0)
        }
        root.addView(title(getString(R.string.title), 17f).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(16, 27, 61))
            setPadding(24, 12, 24, 8)
        })

        tabButtons = arrayOf(
            tabButton(getString(R.string.tab_prepare)),
            tabButton(getString(R.string.tab_preview)),
            tabButton(getString(R.string.tab_monitor))
        )
        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.rgb(16, 27, 61))
            setPadding(16, 0, 16, 8)
        }
        tabButtons.forEachIndexed { index, button ->
            button.setOnClickListener { selectTab(index) }
            tabs.addView(button)
        }
        root.addView(tabs)

        prepareTab = buildPrepareTab()
        previewTab = buildPreviewTab()
        monitorTab = buildMonitorTab()

        tabContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(prepareTab)
            addView(previewTab)
            addView(monitorTab)
        }
        val gesture = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                if (abs(dx) > 100 && abs(dx) > abs(dy) * 1.5f) {
                    val next = if (dx < 0) (activeTab + 1).coerceAtMost(2)
                    else (activeTab - 1).coerceAtLeast(0)
                    selectTab(next)
                    return true
                }
                return false
            }
        })
        tabContainer.setOnTouchListener { _, event -> gesture.onTouchEvent(event) }
        root.addView(tabContainer)
        selectTab(0)
        return root
    }

    private fun twoButtons(left: Button, right: Button): LinearLayout {
        left.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        right.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(left)
            addView(right)
        }
    }

    private fun tabButton(text: String): Button = Button(this).apply {
        this.text = text
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        setTextColor(Color.WHITE)
        textSize = 13f
        setBackgroundResource(R.drawable.tab_inactive)
    }

    private fun selectTab(index: Int) {
        activeTab = index
        prepareTab.visibility = if (index == 0) View.VISIBLE else View.GONE
        previewTab.visibility = if (index == 1) View.VISIBLE else View.GONE
        monitorTab.visibility = if (index == 2) View.VISIBLE else View.GONE
        tabButtons.forEachIndexed { i, button ->
            button.setBackgroundResource(
                if (i == index) R.drawable.tab_active else R.drawable.tab_inactive
            )
            button.setTextColor(if (i == index) Color.rgb(16, 27, 61) else Color.WHITE)
        }
        saveUiState()
    }

    private fun buildPrepareTab(): ScrollView {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 40)
        }
        val pick = actionButton(getString(R.string.select_model))
        pick.setOnClickListener { launchPicker("*/*", REQUEST_PICK_MODEL, getString(R.string.pick_stl)) }
        page.addView(pick)

        modelInfo = TextView(this).apply { text = getString(R.string.model_none); textSize = 14f }
        page.addView(modelInfo)

        modelPreview = StlPreviewView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 540
            ).also { it.topMargin = 8; it.bottomMargin = 8 }
            setBackgroundColor(Color.rgb(236, 244, 246))
        }
        page.addView(modelPreview)

        val tools = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 4, 0, 4)
        }
        val moveTool = actionButton(getString(R.string.tool_move))
        val rotateTool = actionButton(getString(R.string.tool_rotate))
        val resetPos = actionButton(getString(R.string.reset_position))
        fun selectTool(move: Boolean) {
            modelPreview.moveMode = move
            modelPreview.invalidate()
            moveTool.setBackgroundResource(if (move) R.drawable.button_accent else R.drawable.button_primary)
            rotateTool.setBackgroundResource(if (!move) R.drawable.button_accent else R.drawable.button_primary)
        }
        moveTool.setOnClickListener { selectTool(true) }
        rotateTool.setOnClickListener { selectTool(false) }
        resetPos.setOnClickListener { modelPreview.resetView() }
        listOf(moveTool, rotateTool, resetPos).forEach { button ->
            button.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            tools.addView(button)
        }
        page.addView(tools)

        objectInfo = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.rgb(60, 70, 80))
            setPadding(8, 8, 8, 8)
            setBackgroundColor(Color.rgb(245, 248, 250))
        }
        page.addView(objectInfo)
        objectInfo.postDelayed(object : Runnable {
            override fun run() {
                currentMesh?.let { updateObjectInfo(it) }
                objectInfo.postDelayed(this, 400)
            }
        }, 400)
        selectTool(false)

        page.addView(title(getString(R.string.profile_title), 16f))
        profileAdapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, profiles.map { it.name }
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        profileSpinner = Spinner(this).apply { adapter = profileAdapter }
        page.addView(profileSpinner)
        profileHint = TextView(this).apply { textSize = 12f }
        page.addView(profileHint)

        val importProfile = actionButton(getString(R.string.import_profile))
        importProfile.setOnClickListener { launchPicker("*/*", REQUEST_PICK_PROFILE, getString(R.string.pick_profile)) }
        page.addView(importProfile)
        val exportProfile = actionButton(getString(R.string.export_profile))
        exportProfile.setOnClickListener {
            try {
                saveTextToDownloads("cura-mobile-profile.json", "application/json",
                    ProfileManager.exportJson("Cura Mobile", collectSettingsMap()))
                toast(getString(R.string.profile_saved))
            } catch (e: Exception) {
                toast(getString(R.string.profile_export_error, e.message ?: ""))
            }
        }
        page.addView(exportProfile)
        val saveNew = actionButton(getString(R.string.save_profile))
        saveNew.setOnClickListener { saveAsProfile() }
        page.addView(saveNew)
        val delete = actionButton(getString(R.string.delete_profile))
        delete.setOnClickListener { deleteSelectedProfile() }
        page.addView(delete)

        val settingsButton = actionButton(getString(R.string.settings_title))
        page.addView(settingsButton)

        profileSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (suppressProfileListener) return
                if (pos in profiles.indices) {
                    applyProfile(profiles[pos])
                    saveLastProfile(profiles[pos])
                }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        val settingsPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setBackgroundColor(Color.rgb(255, 255, 255))
            setPadding(16, 12, 16, 16)
        }
        settingsFields["layer_height"] = numberField(settingsPanel, getString(R.string.layer_height), pref("set.layer_height", "0.2"))
        settingsFields["infill_sparse_density"] = numberField(settingsPanel, getString(R.string.infill), pref("set.infill_sparse_density", "20"))
        settingsFields["wall_line_count"] = numberField(settingsPanel, getString(R.string.walls), pref("set.wall_line_count", "2"))
        settingsFields["material_print_temperature"] = numberField(settingsPanel, getString(R.string.nozzle_temp), pref("set.material_print_temperature", "205"))
        settingsFields["material_bed_temperature"] = numberField(settingsPanel, getString(R.string.bed_temp), pref("set.material_bed_temperature", "60"))
        settingsFields["speed_print"] = numberField(settingsPanel, getString(R.string.speed), pref("set.speed_print", "60"))

        val expertButton = actionButton(getString(R.string.expert_mode))
        val expertPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        expertDefinitions.forEach { field ->
            val label = getString(field.labelRes)
            val value = pref("exp.${field.key}", field.default)
            if (field.options != null) {
                expertPanel.addView(TextView(this).apply { text = label; textSize = 13f })
                val spinner = Spinner(this).apply {
                    adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item,
                        field.options).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
                    val saved = field.options.indexOf(value)
                    if (saved >= 0) setSelection(saved)
                }
                spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = saveUiState()
                    override fun onNothingSelected(p: AdapterView<*>?) {}
                }
                expertPanel.addView(spinner)
                expertSpinners[field.key] = spinner
            } else {
                val edit = if (field.numeric) numberField(expertPanel, label, value)
                else textField(expertPanel, label, value)
                expertFields[field.key] = edit
            }
        }
        val expertVisible = prefs.getBoolean("expert", false)
        expertPanel.visibility = if (expertVisible) View.VISIBLE else View.GONE
        expertButton.setOnClickListener {
            val show = expertPanel.visibility != View.VISIBLE
            expertPanel.visibility = if (show) View.VISIBLE else View.GONE
            prefs.edit().putBoolean("expert", show).apply()
        }
        settingsPanel.addView(expertButton)
        settingsPanel.addView(expertPanel)
        settingsButton.setOnClickListener {
            settingsPanel.visibility = if (settingsPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        page.addView(settingsPanel)

        return ScrollView(this).apply { addView(page) }
    }

    private fun buildPreviewTab(): ScrollView {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 40)
        }

        // The sliced result is the main content of this stage.
        previewInfo = TextView(this).apply { textSize = 12f }
        page.addView(previewInfo)
        gcodePreview = GcodePreviewView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 620)
                .also { it.topMargin = 8; it.bottomMargin = 8 }
            setBackgroundColor(Color.rgb(250, 250, 252))
        }
        page.addView(gcodePreview)
        previewLayerSeek = SeekBar(this).apply { max = 0 }
        previewLayerSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) = gcodePreview.setLayer(p + 1)
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        page.addView(previewLayerSeek)

        val viewRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(16, 4, 16, 4) }
        fun small(label: String, action: () -> Unit) {
            viewRow.addView(Button(this).apply {
                text = label
                textSize = 11f
                isSingleLine = true
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setTextColor(Color.WHITE)
                setBackgroundResource(R.drawable.button_primary)
                setOnClickListener { action() }
            })
        }
        small("↺") { gcodePreview.rotate(-0.25f, 0f) }
        small("↻") { gcodePreview.rotate(0.25f, 0f) }
        small("↑") { gcodePreview.rotate(0f, -0.15f) }
        small("↓") { gcodePreview.rotate(0f, 0.15f) }
        small("+") { gcodePreview.zoomBy(1.2f) }
        small("−") { gcodePreview.zoomBy(1 / 1.2f) }
        small(getString(R.string.reset_view)) { gcodePreview.resetView() }
        page.addView(viewRow)

        sliceButton = actionButton(getString(R.string.slice), accent = true)
        sliceButton.setOnClickListener { startSlice() }
        page.addView(sliceButton)
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        page.addView(progressBar)
        stageText = TextView(this).apply { textSize = 12f }
        page.addView(stageText)
        status = TextView(this).apply { textSize = 13f }
        page.addView(status)
        stats = TextView(this).apply { textSize = 14f; setTypeface(null, Typeface.BOLD) }
        page.addView(stats)

        val save = actionButton(getString(R.string.save_gcode))
        save.setOnClickListener { saveGcode() }
        page.addView(save)
        val send = actionButton(getString(R.string.send_gcode), accent = true)
        send.setOnClickListener { sendToPrinter() }
        page.addView(send)
        sendStatus = TextView(this).apply {
            textSize = 13f
            setPadding(4, 4, 4, 4)
        }
        page.addView(sendStatus)
        return ScrollView(this).apply { addView(page) }
    }

    private fun buildMonitorTab(): ScrollView {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 40)
        }
        page.addView(title(getString(R.string.printer_title), 16f))
        printerTypeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item,
                arrayOf("OctoPrint", "Klipper (Moonraker)")).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(prefs.getInt("printer.type", 0))
        }
        page.addView(printerTypeSpinner)
        printerUrl = EditText(this).apply {
            hint = getString(R.string.printer_url_hint)
            setText(pref("printer.url", "http://"))
        }
        page.addView(printerUrl)
        printerKey = EditText(this).apply {
            hint = getString(R.string.api_key_hint)
            setText(pref("printer.key", ""))
        }
        page.addView(printerKey)
        remoteName = EditText(this).apply { setText(pref("printer.name", getString(R.string.remote_name))) }
        page.addView(remoteName)
        startPrintCheck = CheckBox(this).apply {
            text = getString(R.string.start_print)
            isChecked = prefs.getBoolean("printer.start", true)
        }
        page.addView(startPrintCheck)

        // Machine settings, like desktop Cura.
        page.addView(title(getString(R.string.machine_settings), 15f))
        page.addView(TextView(this).apply { text = getString(R.string.printer_settings_group); textSize = 13f })
        val bedW = machineNumber(page, "width", getString(R.string.setup_width), "220")
        val bedD = machineNumber(page, "depth", getString(R.string.setup_depth), "220")
        val bedH = machineNumber(page, "height", getString(R.string.setup_height), "250")
        listOf(bedW, bedD, bedH).forEach { field ->
            field.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = applyBedSize()
            })
        }
        val shape = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item,
                arrayOf("Rectangular", "Circular")).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            val saved = pref("machine.shape", "Rectangular")
            val i = (0 until adapter.count).firstOrNull { adapter.getItem(it) == saved }
            if (i != null) setSelection(i)
        }
        page.addView(TextView(this).apply { text = getString(R.string.build_plate_shape); textSize = 13f })
        page.addView(shape)
        machineSpinners["shape"] = shape

        fun machineCheck(key: String, label: String, default: Boolean) {
            val box = CheckBox(this).apply {
                text = label
                isChecked = prefs.getBoolean("machine.$key", default)
            }
            machineChecks[key] = box
            page.addView(box)
        }
        machineCheck("center", getString(R.string.origin_center), false)
        machineCheck("heated", getString(R.string.heated_bed), true)

        page.addView(TextView(this).apply { text = getString(R.string.gcode_flavor); textSize = 13f })
        val flavor = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item,
                arrayOf("Marlin", "RepRap", "Griffin", "Mach3", "Makerbot")).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            val saved = pref("machine.flavor", "Marlin")
            val i = (0 until adapter.count).firstOrNull { adapter.getItem(it) == saved }
            if (i != null) setSelection(i)
        }
        page.addView(flavor)
        machineSpinners["flavor"] = flavor

        page.addView(title(getString(R.string.printhead_settings), 15f))
        machineNumber(page, "min_x", getString(R.string.min_x), "-26")
        machineNumber(page, "min_y", getString(R.string.min_y), "-32")
        machineNumber(page, "max_x", getString(R.string.max_x), "32")
        machineNumber(page, "max_y", getString(R.string.max_y), "34")
        machineNumber(page, "gantry", getString(R.string.gantry_height), "25")
        machineNumber(page, "extruders", getString(R.string.extruder_count), "1")
        machineCheck("apply_offsets", getString(R.string.apply_offsets), true)
        machineCheck("start_first", getString(R.string.start_first), false)

        page.addView(TextView(this).apply { text = getString(R.string.start_gcode); textSize = 13f })
        val startGcode = EditText(this).apply {
            setText(pref("machine.start_gcode", ""))
            minLines = 3
            maxLines = 4
        }
        page.addView(startGcode)
        machineFields["start_gcode"] = startGcode
        page.addView(TextView(this).apply { text = getString(R.string.end_gcode); textSize = 13f })
        val endGcode = EditText(this).apply {
            setText(pref("machine.end_gcode", ""))
            minLines = 3
            maxLines = 4
        }
        page.addView(endGcode)
        machineFields["end_gcode"] = endGcode

        val check = actionButton(getString(R.string.check_connection))
        check.setOnClickListener { withPrinterClient { it.check() } }
        page.addView(check)
        val state = actionButton(getString(R.string.printer_status))
        state.setOnClickListener { withPrinterClient { it.status() } }
        page.addView(state)
        printerStatus = TextView(this).apply { textSize = 13f }
        page.addView(printerStatus)
        return ScrollView(this).apply { addView(page) }
    }

    private fun restoreLastProfile() {
        val last = prefs.getString("last_profile", null) ?: return
        val index = profiles.indexOfFirst { (it.file?.absolutePath ?: ProfileManager.DEFAULT_NAME) == last }
        if (index >= 0) profileSpinner.setSelection(index)
    }

    private fun saveLastProfile(profile: CuraProfile) {
        prefs.edit().putString("last_profile", profile.file?.absolutePath ?: ProfileManager.DEFAULT_NAME).apply()
    }

    private fun saveUiState() {
        if (!::modelInfo.isInitialized) return
        val editor = prefs.edit()
        settingsFields.forEach { (k, f) -> editor.putString("set.$k", f.text?.toString().orEmpty()) }
        expertFields.forEach { (k, f) -> editor.putString("exp.$k", f.text?.toString().orEmpty()) }
        expertSpinners.forEach { (k, s) -> editor.putString("exp.$k", s.selectedItem?.toString().orEmpty()) }
        machineFields.forEach { (k, f) -> editor.putString("machine.$k", f.text?.toString().orEmpty()) }
        machineChecks.forEach { (k, c) -> editor.putBoolean("machine.$k", c.isChecked) }
        machineSpinners.forEach { (k, s) -> editor.putString("machine.$k", s.selectedItem?.toString().orEmpty()) }
        if (::printerTypeSpinner.isInitialized) editor.putInt("printer.type", printerTypeSpinner.selectedItemPosition)
        if (::printerUrl.isInitialized) editor.putString("printer.url", printerUrl.text?.toString().orEmpty())
        if (::printerKey.isInitialized) editor.putString("printer.key", printerKey.text?.toString().orEmpty())
        if (::remoteName.isInitialized) editor.putString("printer.name", remoteName.text?.toString().orEmpty())
        if (::startPrintCheck.isInitialized) editor.putBoolean("printer.start", startPrintCheck.isChecked)
        editor.apply()
    }

    private fun pref(key: String, default: String): String = prefs.getString(key, default) ?: default

    private fun launchPicker(type: String, code: Int, title: String) {
        startActivityForResult(Intent.createChooser(Intent(Intent.ACTION_GET_CONTENT).apply { this.type = type }, title), code)
    }

    private fun title(text: String, size: Float = 20f): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTypeface(null, Typeface.BOLD)
        setTextColor(Color.rgb(30, 90, 80))
        setPadding(0, 10, 0, 8)
    }

    private fun actionButton(text: String, accent: Boolean = false): Button = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 14f
        isSingleLine = true
        setTextColor(Color.WHITE)
        setBackgroundResource(if (accent) R.drawable.button_accent else R.drawable.button_primary)
        minHeight = (48 * resources.displayMetrics.density).toInt()
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .also { it.topMargin = 6; it.bottomMargin = 6 }
    }

    private fun machineNumber(parent: LinearLayout, key: String, label: String, default: String): EditText {
        parent.addView(TextView(this).apply { text = label; textSize = 13f })
        val field = EditText(this).apply {
            setText(pref("machine.$key", default))
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or
                    android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
        }
        parent.addView(field)
        machineFields[key] = field
        return field
    }

    private fun numberField(parent: LinearLayout, label: String, value: String): EditText {
        parent.addView(TextView(this).apply { text = label; textSize = 13f })
        val field = EditText(this).apply {
            setText(value)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        parent.addView(field)
        return field
    }

    private fun textField(parent: LinearLayout, label: String, value: String): EditText {
        parent.addView(TextView(this).apply { text = label; textSize = 13f })
        val field = EditText(this).apply { setText(value) }
        parent.addView(field)
        return field
    }

    private fun applyProfile(profile: CuraProfile) {
        activeProfile = profile
        val values = if (profile.settings.isEmpty()) ProfileManager.builtIn().settings else profile.settings
        for ((key, value) in values) {
            settingsFields[key]?.setText(value)
            expertFields[key]?.setText(value)
            expertSpinners[key]?.let { s ->
                val i = (0 until s.adapter.count).firstOrNull {
                    s.adapter.getItem(it).toString().equals(value, ignoreCase = true)
                }
                if (i != null) s.setSelection(i)
            }
        }
        profileHint.text = when {
            profile.file == null -> getString(R.string.profile_builtin_hint)
            profile.settings.isEmpty() -> getString(R.string.profile_empty_hint)
            else -> getString(R.string.profile_file_hint, profile.file.name, profile.settings.size)
        }
        saveUiState()
    }

    private fun refreshProfiles(selectIndex: Int? = null) {
        suppressProfileListener = true
        profiles = ProfileManager.load(File(filesDir, "profiles")).toMutableList()
        profileAdapter.clear()
        profileAdapter.addAll(profiles.map { it.name })
        profileAdapter.notifyDataSetChanged()
        val index = (selectIndex ?: 0).coerceIn(0, profiles.lastIndex)
        profileSpinner.setSelection(index)
        suppressProfileListener = false
        applyProfile(profiles[index])
        saveLastProfile(profiles[index])
    }

    private fun saveAsProfile() {
        val input = EditText(this).apply { hint = getString(R.string.profile_name_hint) }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.save_profile)).setView(input)
            .setPositiveButton(getString(R.string.save)) { _, _ ->
                val name = input.text?.toString()?.trim().orEmpty()
                if (name.isEmpty()) return@setPositiveButton
                try {
                    val profile = ProfileManager.save(File(filesDir, "profiles"), name, collectSettingsMap())
                    val index = ProfileManager.load(File(filesDir, "profiles"))
                        .indexOfFirst { it.file?.absolutePath == profile.file?.absolutePath }
                    refreshProfiles(index.coerceAtLeast(0))
                    status.text = getString(R.string.profile_saved_local, profile.name)
                } catch (e: Exception) {
                    status.text = getString(R.string.profile_import_error, e.message ?: "")
                }
            }
            .setNegativeButton(getString(R.string.cancel), null).show()
    }

    private fun deleteSelectedProfile() {
        val profile = profiles.getOrNull(profileSpinner.selectedItemPosition)
        if (profile?.file == null) {
            toast(getString(R.string.cannot_delete_default))
            return
        }
        profile.file.delete()
        refreshProfiles(0)
        status.text = getString(R.string.profile_deleted, profile.name)
    }

    private fun startSlice() {
        val stl = modelFile
        if (stl == null) {
            toast(getString(R.string.need_model))
            return
        }
        val map = collectSettingsMap()
        val problem = validateSettings(map)
        if (problem != null) {
            status.text = problem
            toast(problem)
            return
        }
        sliceButton.isEnabled = false
        setSettingsEnabled(false)
        sliceRunning = true
        progressBar.progress = 0
        lastStage = "start"
        stageText.text = getString(R.string.progress_stage, lastStage, 0)
        status.text = getString(R.string.slicing)
        val generation = sliceGeneration
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val poll = object : Runnable {
            override fun run() {
                if (!sliceRunning || generation != sliceGeneration) return
                val percent = (CuraNative.pollProgress() * 100).toInt().coerceIn(0, 100)
                progressBar.progress = percent
                val stage = CuraNative.pollStage()
                if (stage.isNotEmpty()) lastStage = stage
                stageText.text = getString(R.string.progress_stage, lastStage, percent)
                handler.postDelayed(this, 100)
            }
        }
        handler.post(poll)
        val out = File(filesDir, "output.gcode")
        val defs = File(filesDir, "definitions/fdmprinter.def.json").absolutePath
        val extruder = File(filesDir, "definitions/fdmextruder.def.json").absolutePath
        val settings = map.map { "${it.key}=${it.value}" }.toTypedArray()
        Thread {
            var error: String? = null
            var ok = try {
                CuraNative.slice(stl.absolutePath, defs, extruder, out.absolutePath, settings)
            } catch (e: Throwable) {
                error = e.message ?: "unknown native error"
                false
            }
            // The engine sometimes reports success without producing a file (for
            // example when a previous run left its singleton in a bad state).
            // One clean retry recovers from that without bothering the user.
            if (ok && (!out.exists() || out.length() == 0L)) {
                ok = try {
                    CuraNative.slice(stl.absolutePath, defs, extruder, out.absolutePath, settings)
                } catch (e: Throwable) {
                    error = e.message ?: "unknown native error"
                    false
                }
            }
            runOnUiThread {
                sliceRunning = false
                sliceButton.isEnabled = true
                setSettingsEnabled(true)
                // A newer model was loaded while this slice was running.
                if (generation != sliceGeneration) return@runOnUiThread
                if (ok && out.exists() && out.length() > 0) {
                    progressBar.progress = 100
                    gcodeFile = out
                    loadGcodePreviews(out)
                    // CuraEngine in CLI mode writes a placeholder ;TIME:6666 in the
                    // header (the real header is only sent over the GUI socket).
                    // The last ;TIME_ELAPSED: comment is the real print time.
                    val seconds = out.useLines { lines ->
                        var last = 0L
                        for (line in lines) {
                            if (line.startsWith(";TIME_ELAPSED:")) {
                                line.removePrefix(";TIME_ELAPSED:").trim().toFloatOrNull()
                                    ?.let { last = it.toLong() }
                            }
                        }
                        last
                    }
                    val time = if (seconds > 0) getString(R.string.time_suffix, seconds / 60) else ""
                    stats.text = getString(R.string.slice_done, out.length() / 1024, time)
                    status.text = ""
                    if (autoPrint) sendToPrinter()
                } else {
                    status.text = getString(R.string.slice_error, error ?: "engine produced no G-code")
                }
            }
        }.start()
    }

    private fun setSettingsEnabled(enabled: Boolean) {
        settingsFields.values.forEach { it.isEnabled = enabled }
        expertFields.values.forEach { it.isEnabled = enabled }
        expertSpinners.values.forEach { it.isEnabled = enabled }
    }

    private fun validateSettings(settings: Map<String, String>): String? {
        fun number(k: String) = settings[k]?.toFloatOrNull()
        fun check(k: String, min: Float, max: Float, label: String): String? {
            val v = number(k)
            return when {
                v == null -> getString(R.string.val_number, label)
                v < min || v > max -> getString(R.string.val_range, label, "$min", "$max")
                else -> null
            }
        }
        val basic = check("layer_height", 0.01f, 1.0f, getString(R.string.layer_height))
            ?: check("infill_sparse_density", 0f, 100f, getString(R.string.infill))
            ?: check("wall_line_count", 1f, 10f, getString(R.string.walls))
            ?: check("material_print_temperature", 150f, 350f, getString(R.string.nozzle_temp))
            ?: check("material_bed_temperature", 0f, 120f, getString(R.string.bed_temp))
            ?: check("speed_print", 1f, 300f, getString(R.string.speed))
        if (basic != null) return basic
        for (f in expertDefinitions) {
            if (!f.numeric) continue
            val v = settings[f.key] ?: continue
            val parsed = v.toFloatOrNull() ?: return getString(R.string.val_number, getString(f.labelRes))
            if (parsed <= 0f) return getString(R.string.val_range, getString(f.labelRes), "0.01", "1000")
        }
        return null
    }

    /** Defaults from Cura's definition files, used for G-code placeholders. */
    private val gcodeDefaults: Map<String, String> by lazy {
        val values = HashMap<String, String>()
        fun walk(json: JSONObject) {
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = json.opt(key)
                if (value is JSONObject) {
                    if (value.has("default_value")) {
                        values.putIfAbsent(key, value.opt("default_value").toString())
                    }
                    value.optJSONObject("children")?.let { walk(it) }
                }
            }
        }
        listOf("fdmprinter.def.json", "fdmextruder.def.json").forEach { name ->
            try { walk(JSONObject(File(filesDir, "definitions/$name").readText())) }
            catch (_: Exception) {}
        }
        values
    }

    /** Desktop Cura substitutes {setting} placeholders before sending G-code to the engine. */
    private fun resolveGcode(template: String, settings: Map<String, String>): String {
        val values = LinkedHashMap(settings)
        val aliases = mapOf(
            "travel_speed" to "speed_travel",
            "machine_nozzle_size" to "nozzle_size",
            "nozzle_diameter" to "material_diameter",
            "print_area_width" to "machine_width",
            "print_area_depth" to "machine_depth",
            "material_bed_temperature_layer_0" to "material_bed_temperature",
            "material_print_temperature_layer_0" to "material_print_temperature",
            "material_flow_layer_0" to "material_flow",
            "layer_height_0" to "layer_height",
            "extruder_nr" to "machine_extruder_count"
        )
        aliases.forEach { (alias, key) ->
            if (!values.containsKey(alias)) settings[key]?.let { values[alias] = it }
        }
        return Regex("\\{([^{}]+)\\}").replace(template) { match ->
            val key = match.groupValues[1].trim()
            values[key] ?: gcodeDefaults[key] ?: ""
        }
    }

    private fun collectSettingsMap(): LinkedHashMap<String, String> {
        val result = LinkedHashMap<String, String>()
        result.putAll(activeProfile.settings)
        fun field(k: String) = settingsFields[k]?.text?.toString()?.trim().orEmpty()
        val layerHeight = field("layer_height").toFloatOrNull() ?: 0.2f
        val density = field("infill_sparse_density").toFloatOrNull() ?: 20f
        val lineWidth = 0.4f
        result["layer_height"] = "$layerHeight"
        result["resolution"] = "$lineWidth"
        result["infill_sparse_density"] = "$density"
        result["infill_line_distance"] = if (density > 0f) "${lineWidth * 100f / density}" else "999999"
        for (k in listOf("wall_line_count", "material_print_temperature", "material_bed_temperature", "speed_print")) {
            val v = field(k)
            if (v.isNotEmpty()) result[k] = v
        }
        for ((k, e) in expertFields) {
            val v = e.text?.toString()?.trim().orEmpty()
            if (v.isNotEmpty()) result[k] = v
        }
        for ((k, s) in expertSpinners) {
            val v = s.selectedItem?.toString()?.trim().orEmpty()
            if (v.isNotEmpty()) result[k] = v
        }
        // Machine settings from the Printer tab override the profile/expert values.
        fun machine(key: String) = machineFields[key]?.text?.toString()?.trim().orEmpty()
        result["machine_width"] = machine("width").ifEmpty { pref("machine.width", "220") }
        result["machine_depth"] = machine("depth").ifEmpty { pref("machine.depth", "220") }
        result["machine_height"] = machine("height").ifEmpty { pref("machine.height", "250") }
        result["machine_extruder_count"] = machine("extruders").ifEmpty { "1" }
        result["machine_center_is_zero"] =
            if (machineChecks["center"]?.isChecked == true) "true" else "false"
        machineSpinners["flavor"]?.selectedItem?.toString()?.let { result["machine_gcode_flavor"] = it }
        result["material_print_temperature_layer_0"] = result["material_print_temperature"] ?: "205"
        result["material_bed_temperature_layer_0"] = result["material_bed_temperature"] ?: "60"
        val oldStart = "G28 ;Home\nG90 ; absolute"
        val oldEnd = "M104 S0\nM140 S0\nG28 X0 Y0"
        machine("start_gcode").takeIf { it.isNotEmpty() && it != oldStart }
            ?.let { result["machine_start_gcode"] = resolveGcode(it, result) }
        machine("end_gcode").takeIf { it.isNotEmpty() && it != oldEnd }
            ?.let { result["machine_end_gcode"] = resolveGcode(it, result) }
        return result
    }

    private fun copyDefinitions() {
        val dir = File(filesDir, "definitions")
        dir.mkdirs()
        for (name in listOf("fdmprinter.def.json", "fdmextruder.def.json")) {
            val target = File(dir, name)
            if (!target.exists()) assets.open("definitions/$name").use { input ->
                FileOutputStream(target).use { output -> input.copyTo(output) }
            }
        }
    }

    private fun saveGcode() {
        val file = gcodeFile
        if (file == null) { toast(getString(R.string.need_slice)); return }
        try {
            saveBytesToDownloads("cura-mobile.gcode", "text/plain", file.readBytes())
            toast(getString(R.string.gcode_saved))
        } catch (e: Exception) { toast(getString(R.string.save_error, e.message ?: "")) }
    }

    private fun saveTextToDownloads(name: String, mime: String, text: String) =
        saveBytesToDownloads(name, mime, text.toByteArray(Charsets.UTF_8))

    private fun saveBytesToDownloads(name: String, mime: String, bytes: ByteArray) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("No output")
        contentResolver.openOutputStream(uri).use { it!!.write(bytes) }
    }

    private fun normalizeUrl(raw: String): String {
        val v = raw.trim()
        return when {
            v.startsWith("http://", true) || v.startsWith("https://", true) -> v
            v.isEmpty() -> "http://"
            else -> "http://$v"
        }
    }

    private fun printerClient(): PrinterClient? {
        val url = normalizeUrl(printerUrl.text.toString())
        if (url == "http://") { toast(getString(R.string.need_url)); return null }
        return PrinterClient(url, printerKey.text.toString().trim(),
            if (printerTypeSpinner.selectedItemPosition == 0) PrinterType.OCTOPRINT else PrinterType.KLIPPER)
    }

    private fun showPrinterResult(result: PrinterResult) {
        printerStatus.text = result.message
        if (::sendStatus.isInitialized) sendStatus.text = result.message
        if (::status.isInitialized) status.text = result.message
        toast(result.message)
    }

    private fun withPrinterClient(action: (PrinterClient) -> PrinterResult) {
        val client = printerClient() ?: return
        saveUiState()
        showPrinterResult(PrinterResult(true, getString(R.string.querying)))
        Thread {
            val result = try { action(client) } catch (e: Exception) { PrinterResult(false, e.message ?: "Error") }
            runOnUiThread { showPrinterResult(result) }
        }.start()
    }

    private fun stopPrinterPolling() {
        printerPollRunnable?.let { printerPollHandler?.removeCallbacks(it) }
        printerPollHandler = null
        printerPollRunnable = null
    }

    /** Keep the printer state visible after upload, refreshing every 5 seconds. */
    private fun startPrinterPolling() {
        stopPrinterPolling()
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val runnable = object : Runnable {
            var attempts = 0
            override fun run() {
                val client = printerClient()
                if (client == null || attempts++ >= 60) { stopPrinterPolling(); return }
                Thread {
                    val result = try { client.status() }
                    catch (e: Exception) { PrinterResult(false, e.message ?: "Error") }
                    runOnUiThread {
                        printerStatus.text = result.message
                        if (::sendStatus.isInitialized) sendStatus.text = result.message
                        if (::status.isInitialized) status.text = result.message
                        val active = result.ok && (
                            result.message.contains("printing", ignoreCase = true) ||
                            result.message.contains("печат", ignoreCase = true))
                        if (active) handler.postDelayed(this, 5000) else stopPrinterPolling()
                    }
                }.start()
            }
        }
        printerPollHandler = handler
        printerPollRunnable = runnable
        handler.postDelayed(runnable, 5000)
    }

    private fun sendToPrinter() {
        val file = gcodeFile
        if (file == null) { toast(getString(R.string.need_slice)); return }
        val client = printerClient() ?: return
        val name = remoteName.text.toString().trim().ifEmpty { "cura-mobile.gcode" }
        val start = startPrintCheck.isChecked
        saveUiState()
        stopPrinterPolling()
        val pending = PrinterResult(true, getString(R.string.uploading))
        printerStatus.text = pending.message
        if (::sendStatus.isInitialized) sendStatus.text = pending.message
        if (::status.isInitialized) status.text = pending.message
        Thread {
            val result = try { client.uploadAndPrint(file, name, start) }
            catch (e: Exception) { PrinterResult(false, e.message ?: "Error") }
            runOnUiThread {
                showPrinterResult(result)
                if (result.ok && start) startPrinterPolling()
            }
        }.start()
    }

    private fun displayName(uri: Uri): String? {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0) return c.getString(i)
            }
        }
        return null
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
