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
import android.text.Editable
import android.text.TextWatcher
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream

data class ExpertField(
    val key: String,
    val labelRes: Int,
    val default: String,
    val numeric: Boolean,
    val options: List<String>? = null
)

class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var modelInfo: TextView
    private lateinit var status: TextView
    private lateinit var stats: TextView
    private lateinit var stageText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var modelPreview: StlPreviewView
    private lateinit var layerPreview: LayerPreviewView
    private lateinit var layerSeek: SeekBar
    private lateinit var sliceButton: Button

    private lateinit var profileSpinner: Spinner
    private lateinit var profileAdapter: ArrayAdapter<String>
    private lateinit var profileHint: TextView
    private lateinit var rotateButton: Button
    private lateinit var expertButton: Button
    private lateinit var expertPanel: LinearLayout

    private var profiles: MutableList<CuraProfile> = mutableListOf()
    private var activeProfile: CuraProfile = ProfileManager.builtIn()
    private var suppressProfileListener = false
    private val settingsFields = LinkedHashMap<String, EditText>()
    private val expertFields = LinkedHashMap<String, EditText>()
    private val expertSpinners = LinkedHashMap<String, Spinner>()

    private lateinit var printerTypeSpinner: Spinner
    private lateinit var printerUrl: EditText
    private lateinit var printerKey: EditText
    private lateinit var remoteName: EditText
    private lateinit var startPrintCheck: CheckBox
    private lateinit var printerStatus: TextView

    private var modelFile: File? = null
    private var gcodeFile: File? = null
    private var autoPrint = false
    private var lastStage = "start"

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
        restoreLastProfile()

        // Restore the last model/G-code so previews still work after a restart.
        val cachedModel = File(filesDir, "model.stl")
        if (cachedModel.exists() && cachedModel.length() > 0) {
            modelFile = cachedModel
            modelInfo.text = getString(R.string.model_loaded, cachedModel.name)
            try {
                modelPreview.setMesh(StlParser.parse(cachedModel))
            } catch (_: Exception) {
                // A broken cached mesh must not prevent startup.
            }
        }
        val cachedGcode = File(filesDir, "output.gcode")
        if (cachedGcode.exists() && cachedGcode.length() > 0) gcodeFile = cachedGcode

        status.text = getString(R.string.engine, safeEngineVersion())

        // Debug/test hooks used from adb; ignored during normal use.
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

    private fun handleExtras(source: Intent) {
        source.getStringExtra("printer_url")?.let { printerUrl.setText(it) }
        source.getStringExtra("printer_type")?.let {
            if (it.equals("klipper", ignoreCase = true)) printerTypeSpinner.setSelection(1)
        }
        source.getStringExtra("api_key")?.let { printerKey.setText(it) }
        autoPrint = source.getBooleanExtra("auto_print", false)
        source.getStringExtra("profile_path")?.let { path ->
            val file = File(path)
            if (file.exists()) handlePickedProfile(Uri.fromFile(file))
        }
        source.getStringExtra("stl_path")?.let { path ->
            val file = File(path)
            if (file.exists()) {
                modelFile = file
                modelInfo.text = getString(R.string.model_loaded, file.name)
                try {
                    modelPreview.setMesh(StlParser.parse(file))
                    startSlice()
                } catch (e: Exception) {
                    status.text = getString(R.string.error_read_model, e.message ?: "")
                }
            }
        }
        // Prevent stale adb extras from firing again on a later intent delivery.
        source.replaceExtras(Bundle())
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
        try {
            contentResolver.openInputStream(uri).use { input ->
                FileOutputStream(target).use { output -> input?.copyTo(output) }
            }
            val name = displayName(uri) ?: "model.stl"
            modelFile = target
            gcodeFile = null
            modelInfo.text = getString(R.string.model_loaded, name)
            status.text = getString(R.string.model_loaded, name)
            modelPreview.setMesh(StlParser.parse(target))
            stats.text = ""
            layerSeek.max = 0
            layerPreview.showLayer(-1)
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
            status.text = getString(
                R.string.profile_imported, profile.name, profile.settings.size
            )
        } catch (e: Exception) {
            status.text = getString(R.string.profile_import_error, e.message ?: "")
        }
    }

    private fun saveAsProfile() {
        val input = EditText(this).apply { hint = getString(R.string.profile_name_hint) }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.save_profile))
            .setView(input)
            .setPositiveButton(getString(R.string.save)) { _, _ ->
                val name = input.text?.toString()?.trim().orEmpty()
                if (name.isEmpty()) {
                    toast(getString(R.string.profile_name_hint))
                    return@setPositiveButton
                }
                try {
                    val profile = ProfileManager.save(
                        File(filesDir, "profiles"), name, collectSettingsMap()
                    )
                    val index = ProfileManager.load(File(filesDir, "profiles"))
                        .indexOfFirst { it.file?.absolutePath == profile.file?.absolutePath }
                    refreshProfiles(index.coerceAtLeast(0))
                    status.text = getString(R.string.profile_saved_local, profile.name)
                } catch (e: Exception) {
                    status.text = getString(R.string.profile_import_error, e.message ?: "")
                }
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun deleteSelectedProfile() {
        val profile = profiles.getOrNull(profileSpinner.selectedItemPosition)
        if (profile == null || profile.file == null) {
            toast(getString(R.string.cannot_delete_default))
            return
        }
        val deleted = profile.name
        try {
            profile.file.delete()
            refreshProfiles(0)
            status.text = getString(R.string.profile_deleted, deleted)
        } catch (e: Exception) {
            status.text = getString(R.string.profile_import_error, e.message ?: "")
        }
    }

    private fun safeEngineVersion(): String = getString(R.string.engine_version)

    private fun buildUi(): ScrollView {
        val statusBarHeight = resources.getIdentifier("status_bar_height", "dimen", "android")
            .takeIf { it > 0 }
            ?.let { resources.getDimensionPixelSize(it) }
            ?: 0
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32 + statusBarHeight, 32, 48)
        }
        root.addView(title(getString(R.string.title)))

        val pick = Button(this).apply { text = getString(R.string.select_model) }
        pick.setOnClickListener { launchPicker("*/*", REQUEST_PICK_MODEL, getString(R.string.pick_stl)) }
        root.addView(pick)

        modelInfo = TextView(this).apply { text = getString(R.string.model_none); textSize = 15f }
        root.addView(modelInfo)

        rotateButton = Button(this).apply { text = getString(R.string.rotate_model) }
        rotateButton.setOnClickListener {
            val enabled = !modelPreview.rotationEnabled
            modelPreview.rotationEnabled = enabled
            rotateButton.isSelected = enabled
            rotateButton.setBackgroundColor(
                if (enabled) Color.rgb(120, 190, 140) else Color.rgb(224, 224, 224)
            )
            prefs.edit().putBoolean("rotate", enabled).apply()
        }
        root.addView(rotateButton)

        modelPreview = StlPreviewView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 380)
                .also { it.topMargin = 12; it.bottomMargin = 12 }
            setBackgroundColor(Color.rgb(238, 244, 250))
            rotationEnabled = prefs.getBoolean("rotate", false)
        }
        rotateButton.isSelected = modelPreview.rotationEnabled
        if (modelPreview.rotationEnabled) {
            rotateButton.setBackgroundColor(Color.rgb(120, 190, 140))
        }
        root.addView(modelPreview)

        // ---- Profiles ----
        root.addView(title(getString(R.string.profile_title), 17f))
        profileAdapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, profiles.map { it.name }
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        profileSpinner = Spinner(this).apply { adapter = profileAdapter }
        root.addView(profileSpinner)

        profileHint = TextView(this).apply { textSize = 13f }
        root.addView(profileHint)

        val importProfile = Button(this).apply { text = getString(R.string.import_profile) }
        importProfile.setOnClickListener {
            launchPicker("*/*", REQUEST_PICK_PROFILE, getString(R.string.pick_profile))
        }
        root.addView(importProfile)

        val exportProfile = Button(this).apply { text = getString(R.string.export_profile) }
        exportProfile.setOnClickListener {
            try {
                val json = ProfileManager.exportJson("Cura Mobile", collectSettingsMap())
                saveTextToDownloads("cura-mobile-profile.json", "application/json", json)
                toast(getString(R.string.profile_saved))
            } catch (e: Exception) {
                toast(getString(R.string.profile_export_error, e.message ?: ""))
            }
        }
        root.addView(exportProfile)

        val saveNew = Button(this).apply { text = getString(R.string.save_profile) }
        saveNew.setOnClickListener { saveAsProfile() }
        root.addView(saveNew)

        val delete = Button(this).apply { text = getString(R.string.delete_profile) }
        delete.setOnClickListener { deleteSelectedProfile() }
        root.addView(delete)

        // ---- Basic settings ----
        root.addView(title(getString(R.string.settings_title), 17f))
        settingsFields["layer_height"] =
            numberField(root, getString(R.string.layer_height), pref("set.layer_height", "0.2"))
        settingsFields["infill_sparse_density"] =
            numberField(root, getString(R.string.infill), pref("set.infill_sparse_density", "20"))
        settingsFields["wall_line_count"] =
            numberField(root, getString(R.string.walls), pref("set.wall_line_count", "2"))
        settingsFields["material_print_temperature"] =
            numberField(root, getString(R.string.nozzle_temp), pref("set.material_print_temperature", "205"))
        settingsFields["material_bed_temperature"] =
            numberField(root, getString(R.string.bed_temp), pref("set.material_bed_temperature", "60"))
        settingsFields["speed_print"] =
            numberField(root, getString(R.string.speed), pref("set.speed_print", "60"))

        expertButton = Button(this).apply { text = getString(R.string.expert_mode) }
        expertButton.setOnClickListener {
            val show = expertPanel.visibility != View.VISIBLE
            expertPanel.visibility = if (show) View.VISIBLE else View.GONE
            expertButton.isSelected = show
            prefs.edit().putBoolean("expert", show).apply()
        }
        root.addView(expertButton)

        expertPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        expertDefinitions.forEach { field ->
            val label = getString(field.labelRes)
            val value = pref("exp.${field.key}", field.default)
            if (field.options != null) {
                expertPanel.addView(TextView(this).apply { text = label; textSize = 14f })
                val spinner = Spinner(this).apply {
                    adapter = ArrayAdapter(
                        this@MainActivity,
                        android.R.layout.simple_spinner_item,
                        field.options
                    ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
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
        root.addView(expertPanel)
        val expertVisible = prefs.getBoolean("expert", false)
        expertPanel.visibility = if (expertVisible) View.VISIBLE else View.GONE
        expertButton.isSelected = expertVisible

        profileSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressProfileListener) return
                if (position in profiles.indices) {
                    applyProfile(profiles[position])
                    saveLastProfile(profiles[position])
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        sliceButton = Button(this).apply { text = getString(R.string.slice) }
        sliceButton.setOnClickListener { startSlice() }
        root.addView(sliceButton)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        root.addView(progressBar)

        stageText = TextView(this).apply { textSize = 13f }
        root.addView(stageText)

        status = TextView(this).apply { textSize = 14f }
        root.addView(status)

        stats = TextView(this).apply {
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
        }
        root.addView(stats)

        val save = Button(this).apply { text = getString(R.string.save_gcode) }
        save.setOnClickListener { saveGcode() }
        root.addView(save)

        // ---- Printer ----
        root.addView(title(getString(R.string.printer_title), 17f))
        printerTypeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_item,
                arrayOf("OctoPrint", "Klipper (Moonraker)")
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        }
        printerTypeSpinner.setSelection(prefs.getInt("printer.type", 0))
        root.addView(printerTypeSpinner)

        printerUrl = EditText(this).apply {
            hint = getString(R.string.printer_url_hint)
            setText(pref("printer.url", "http://"))
        }
        root.addView(printerUrl)
        printerKey = EditText(this).apply {
            hint = getString(R.string.api_key_hint)
            setText(pref("printer.key", ""))
        }
        root.addView(printerKey)
        remoteName = EditText(this).apply {
            setText(pref("printer.name", getString(R.string.remote_name)))
        }
        root.addView(remoteName)
        startPrintCheck = CheckBox(this).apply {
            text = getString(R.string.start_print)
            isChecked = prefs.getBoolean("printer.start", true)
        }
        root.addView(startPrintCheck)

        val check = Button(this).apply { text = getString(R.string.check_connection) }
        check.setOnClickListener { withPrinterClient { it.check() } }
        root.addView(check)

        val send = Button(this).apply { text = getString(R.string.send_gcode) }
        send.setOnClickListener { sendToPrinter() }
        root.addView(send)

        val printerState = Button(this).apply { text = getString(R.string.printer_status) }
        printerState.setOnClickListener { withPrinterClient { it.status() } }
        root.addView(printerState)

        printerStatus = TextView(this).apply { textSize = 14f }
        root.addView(printerStatus)

        // ---- Layer preview ----
        root.addView(title(getString(R.string.layer_preview), 17f))
        layerSeek = SeekBar(this).apply { max = 0 }
        layerSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                layerPreview.showLayer(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        root.addView(layerSeek)

        layerPreview = LayerPreviewView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 360)
                .also { it.topMargin = 12 }
            setBackgroundColor(Color.rgb(248, 248, 248))
        }
        root.addView(layerPreview)

        val previewButton = Button(this).apply { text = getString(R.string.preview_gcode) }
        previewButton.setOnClickListener { openGcodePreview() }
        root.addView(previewButton)

        // Save every edit immediately: force-stop or a crash must not lose settings.
        (settingsFields.values + expertFields.values + listOf(printerUrl, printerKey, remoteName))
            .forEach { field ->
                field.addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                    override fun afterTextChanged(s: Editable?) = saveUiState()
                })
            }
        printerTypeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = saveUiState()
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        startPrintCheck.setOnCheckedChangeListener { _, _ -> saveUiState() }

        status.text = getString(R.string.preparing)
        return ScrollView(this).apply { addView(root) }
    }

    private fun restoreLastProfile() {
        val last = prefs.getString("last_profile", null) ?: return
        val index = profiles.indexOfFirst {
            (it.file?.absolutePath ?: ProfileManager.DEFAULT_NAME) == last
        }
        if (index >= 0) profileSpinner.setSelection(index)
    }

    private fun saveLastProfile(profile: CuraProfile) {
        val id = profile.file?.absolutePath ?: ProfileManager.DEFAULT_NAME
        prefs.edit().putString("last_profile", id).apply()
    }

    /** Persist every editable value so rotation, language change or restart keeps them. */
    private fun saveUiState() {
        if (!::modelInfo.isInitialized) return
        val editor = prefs.edit()
        settingsFields.forEach { (key, field) ->
            editor.putString("set.$key", field.text?.toString().orEmpty())
        }
        expertFields.forEach { (key, field) ->
            editor.putString("exp.$key", field.text?.toString().orEmpty())
        }
        expertSpinners.forEach { (key, spinner) ->
            editor.putString("exp.$key", spinner.selectedItem?.toString().orEmpty())
        }
        if (::printerTypeSpinner.isInitialized) {
            editor.putInt("printer.type", printerTypeSpinner.selectedItemPosition)
        }
        if (::printerUrl.isInitialized) editor.putString("printer.url", printerUrl.text?.toString().orEmpty())
        if (::printerKey.isInitialized) editor.putString("printer.key", printerKey.text?.toString().orEmpty())
        if (::remoteName.isInitialized) editor.putString("printer.name", remoteName.text?.toString().orEmpty())
        if (::startPrintCheck.isInitialized) editor.putBoolean("printer.start", startPrintCheck.isChecked)
        editor.apply()
    }

    private fun pref(key: String, default: String): String =
        prefs.getString(key, default) ?: default

    private fun launchPicker(type: String, requestCode: Int, chooser: String) {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply { this.type = type }
        startActivityForResult(Intent.createChooser(intent, chooser), requestCode)
    }

    private fun title(text: String, size: Float = 20f): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTypeface(null, Typeface.BOLD)
        setPadding(0, 16, 0, 12)
    }

    private fun numberField(parent: LinearLayout, label: String, value: String): EditText {
        parent.addView(TextView(this).apply { text = label; textSize = 14f })
        val field = EditText(this).apply {
            setText(value)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                    android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        parent.addView(field)
        return field
    }

    private fun textField(parent: LinearLayout, label: String, value: String): EditText {
        parent.addView(TextView(this).apply { text = label; textSize = 14f })
        val field = EditText(this).apply { setText(value) }
        parent.addView(field)
        return field
    }

    private fun applyProfile(profile: CuraProfile) {
        activeProfile = profile
        // Profiles with no explicit values fall back to the built-in defaults.
        val values = if (profile.settings.isEmpty()) ProfileManager.builtIn().settings
        else profile.settings
        for ((key, value) in values) {
            settingsFields[key]?.setText(value)
            expertFields[key]?.setText(value)
            expertSpinners[key]?.let { spinner ->
                val index = (0 until spinner.adapter.count).firstOrNull {
                    spinner.adapter.getItem(it).toString().equals(value, ignoreCase = true)
                }
                if (index != null) spinner.setSelection(index)
            }
        }
        profileHint.text = if (profile.file == null) {
            getString(R.string.profile_builtin_hint)
        } else {
            getString(R.string.profile_file_hint, profile.file.name, profile.settings.size)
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
        progressBar.progress = 0
        lastStage = "start"
        stageText.text = getString(R.string.progress_stage, lastStage, 0)
        status.text = getString(R.string.slicing)

        CuraNative.progressListener = { progress ->
            runOnUiThread {
                val percent = (progress * 100).toInt().coerceIn(0, 100)
                progressBar.progress = percent
                stageText.text = getString(R.string.progress_stage, lastStage, percent)
            }
        }
        CuraNative.stageListener = { stage ->
            runOnUiThread {
                lastStage = stage
                stageText.text = getString(R.string.progress_stage, lastStage, progressBar.progress)
            }
        }

        val out = File(filesDir, "output.gcode")
        val definitions = File(filesDir, "definitions/fdmprinter.def.json").absolutePath
        val extruder = File(filesDir, "definitions/fdmextruder.def.json").absolutePath
        val settings = map.map { "${it.key}=${it.value}" }.toTypedArray()

        Thread {
            val ok = try {
                CuraNative.slice(stl.absolutePath, definitions, extruder, out.absolutePath, settings)
            } catch (e: Throwable) {
                runOnUiThread { status.text = getString(R.string.slice_error, e.message ?: "") }
                false
            }
            runOnUiThread {
                CuraNative.progressListener = null
                CuraNative.stageListener = null
                sliceButton.isEnabled = true
                setSettingsEnabled(true)
                if (ok && out.exists() && out.length() > 0) {
                    progressBar.progress = 100
                    gcodeFile = out
                    layerPreview.loadGcode(out)
                    val indices = layerPreview.layerIndices
                    layerSeek.max = (indices.size - 1).coerceAtLeast(0)
                    layerSeek.progress = 0
                    val layers = if (indices.isEmpty()) 0 else indices.maxOrNull()!! + 1
                    val seconds = out.useLines { lines ->
                        lines.firstOrNull { it.startsWith(";TIME:") }
                            ?.removePrefix(";TIME:")?.trim()?.toLongOrNull()
                    } ?: 0L
                    val time = if (seconds > 0) getString(R.string.time_suffix, seconds / 60) else ""
                    stats.text = getString(R.string.slice_done, out.length() / 1024, layers, time)
                    status.text = ""
                    if (autoPrint) sendToPrinter()
                } else {
                    status.text = getString(R.string.slice_failed)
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
        fun number(key: String) = settings[key]?.toFloatOrNull()
        fun check(key: String, min: Float, max: Float, label: String): String? {
            val value = number(key)
            return when {
                value == null -> getString(R.string.val_number, label)
                value < min || value > max -> getString(R.string.val_range, label, "$min", "$max")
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

        for (field in expertDefinitions) {
            if (!field.numeric) continue
            val value = settings[field.key] ?: continue
            val parsed = value.toFloatOrNull()
                ?: return getString(R.string.val_number, getString(field.labelRes))
            if (parsed <= 0f) {
                return getString(R.string.val_range, getString(field.labelRes), "0.01", "1000")
            }
        }
        return null
    }

    private fun collectSettingsMap(): LinkedHashMap<String, String> {
        val result = LinkedHashMap<String, String>()
        // Profile provides all stored settings (including ones without UI fields);
        // values currently visible in the UI override them.
        result.putAll(activeProfile.settings)
        fun field(key: String) = settingsFields[key]?.text?.toString()?.trim().orEmpty()

        val layerHeight = field("layer_height").toFloatOrNull() ?: 0.2f
        val density = field("infill_sparse_density").toFloatOrNull() ?: 20f
        val lineWidth = 0.4f
        result["layer_height"] = "$layerHeight"
        result["resolution"] = "$lineWidth"
        result["infill_sparse_density"] = "$density"
        result["infill_line_distance"] =
            if (density > 0f) "${lineWidth * 100f / density}" else "999999"
        for (key in listOf(
            "wall_line_count", "material_print_temperature",
            "material_bed_temperature", "speed_print"
        )) {
            val value = field(key)
            if (value.isNotEmpty()) result[key] = value
        }
        for ((key, edit) in expertFields) {
            val value = edit.text?.toString()?.trim().orEmpty()
            if (value.isNotEmpty()) result[key] = value
        }
        for ((key, spinner) in expertSpinners) {
            val value = spinner.selectedItem?.toString()?.trim().orEmpty()
            if (value.isNotEmpty()) result[key] = value
        }
        return result
    }

    private fun copyDefinitions() {
        val dir = File(filesDir, "definitions")
        dir.mkdirs()
        for (name in listOf("fdmprinter.def.json", "fdmextruder.def.json")) {
            val target = File(dir, name)
            if (!target.exists()) {
                assets.open("definitions/$name").use { input ->
                    FileOutputStream(target).use { output -> input.copyTo(output) }
                }
            }
        }
    }

    private fun saveGcode() {
        val file = gcodeFile
        if (file == null) {
            toast(getString(R.string.need_slice))
            return
        }
        try {
            saveBytesToDownloads(
                "cura-mobile.gcode", "text/plain", file.readBytes()
            )
            toast(getString(R.string.gcode_saved))
        } catch (e: Exception) {
            toast(getString(R.string.save_error, e.message ?: ""))
        }
    }

    private fun saveTextToDownloads(name: String, mime: String, text: String) {
        saveBytesToDownloads(name, mime, text.toByteArray(Charsets.UTF_8))
    }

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

    private fun openGcodePreview() {
        val file = gcodeFile
        if (file == null) {
            toast(getString(R.string.need_slice))
            return
        }
        val intent = Intent(this, GcodePreviewActivity::class.java)
            .putExtra("path", file.absolutePath)
        startActivity(intent)
    }

    private fun normalizeUrl(raw: String): String {
        val value = raw.trim()
        return when {
            value.startsWith("http://", true) || value.startsWith("https://", true) -> value
            value.isEmpty() -> "http://"
            else -> "http://$value"
        }
    }

    private fun withPrinterClient(action: (PrinterClient) -> PrinterResult) {
        val url = normalizeUrl(printerUrl.text.toString())
        if (url == "http://") {
            toast(getString(R.string.need_url))
            return
        }
        val client = PrinterClient(
            url, printerKey.text.toString().trim(),
            if (printerTypeSpinner.selectedItemPosition == 0) PrinterType.OCTOPRINT
            else PrinterType.KLIPPER
        )
        saveUiState()
        printerStatus.text = getString(R.string.querying)
        Thread {
            val result = try {
                action(client)
            } catch (e: Exception) {
                PrinterResult(false, e.message ?: "Error")
            }
            runOnUiThread { printerStatus.text = result.message }
        }.start()
    }

    private fun sendToPrinter() {
        val file = gcodeFile
        if (file == null) {
            toast(getString(R.string.need_slice))
            return
        }
        val url = normalizeUrl(printerUrl.text.toString())
        if (url == "http://") {
            toast(getString(R.string.need_url))
            return
        }
        val client = PrinterClient(
            url, printerKey.text.toString().trim(),
            if (printerTypeSpinner.selectedItemPosition == 0) PrinterType.OCTOPRINT
            else PrinterType.KLIPPER
        )
        val name = remoteName.text.toString().trim().ifEmpty { "cura-mobile.gcode" }
        val start = startPrintCheck.isChecked
        saveUiState()
        printerStatus.text = getString(R.string.uploading)
        Thread {
            val result = client.uploadAndPrint(file, name, start)
            runOnUiThread { printerStatus.text = result.message }
        }.start()
    }

    private fun displayName(uri: Uri): String? {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) return cursor.getString(index)
            }
        }
        return null
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
