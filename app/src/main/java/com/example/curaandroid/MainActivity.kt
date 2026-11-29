package com.example.curaandroid

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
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
import android.widget.SeekBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream

class MainActivity : Activity() {

    private lateinit var modelInfo: TextView
    private lateinit var status: TextView
    private lateinit var stats: TextView
    private lateinit var modelPreview: StlPreviewView
    private lateinit var layerPreview: LayerPreviewView
    private lateinit var layerSeek: SeekBar
    private lateinit var sliceButton: Button

    private lateinit var profileSpinner: Spinner
    private lateinit var profileAdapter: ArrayAdapter<String>
    private lateinit var profileHint: TextView
    private var profiles: MutableList<CuraProfile> = mutableListOf()
    private var activeProfile: CuraProfile = ProfileManager.builtIn()

    private lateinit var printerTypeSpinner: Spinner
    private lateinit var printerUrl: EditText
    private lateinit var printerKey: EditText
    private lateinit var remoteName: EditText
    private lateinit var startPrintCheck: CheckBox
    private lateinit var printerStatus: TextView

    private var modelFile: File? = null
    private var gcodeFile: File? = null
    private var autoPrint = false
    private val settingsFields = LinkedHashMap<String, EditText>()

    companion object {
        private const val REQUEST_PICK_MODEL = 1001
        private const val REQUEST_PICK_PROFILE = 1002
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        copyDefinitions()
        profiles = ProfileManager.load(File(filesDir, "profiles")).toMutableList()
        activeProfile = profiles.first()
        setContentView(buildUi())
        status.text = "Ядро: ${safeEngineVersion()}\nВыберите STL-файл и нажмите «Слайсить»."
        handleExtras(intent)
    }

    override fun onNewIntent(newIntent: Intent) {
        super.onNewIntent(newIntent)
        setIntent(newIntent)
        handleExtras(newIntent)
    }

    /** Debug/test hooks used from adb; ignored during normal use. */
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
                modelInfo.text = "Модель: ${file.name}"
                try {
                    modelPreview.setMesh(StlParser.parse(file))
                    startSlice()
                } catch (e: Exception) {
                    status.text = "Ошибка модели: ${e.message}"
                }
            }
        }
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
            modelInfo.text = "Модель: $name"
            status.text = "Модель загружена: $name"
            modelPreview.setMesh(StlParser.parse(target))
            stats.text = ""
            layerSeek.max = 0
            layerPreview.showLayer(-1)
        } catch (e: Exception) {
            status.text = "Ошибка чтения модели: ${e.message}"
        }
    }

    private fun handlePickedProfile(uri: Uri) {
        val temporary = File(filesDir, "incoming_profile.json")
        try {
            contentResolver.openInputStream(uri).use { input ->
                FileOutputStream(temporary).use { output -> input?.copyTo(output) }
            }
            val directory = File(filesDir, "profiles")
            val name = displayName(uri)?.removeSuffix(".json") ?: "profile"
            val profile = ProfileManager.store(directory, temporary, name)
            temporary.delete()
            refreshProfiles()
            val index = profiles.indexOfFirst { it.file?.absolutePath == profile.file?.absolutePath }
            profileSpinner.setSelection(index.coerceAtLeast(0))
            status.text = "Профиль импортирован: ${profile.name} (${profile.settings.size} параметров)"
        } catch (e: Exception) {
            status.text = "Ошибка импорта профиля: ${e.message}"
        }
    }

    private fun safeEngineVersion(): String = try {
        CuraNative.engineVersion()
    } catch (e: Throwable) {
        "не загружено (${e.message})"
    }

    private fun buildUi(): ScrollView {
        val statusBarHeight = resources.getIdentifier("status_bar_height", "dimen", "android")
            .takeIf { it > 0 }
            ?.let { resources.getDimensionPixelSize(it) }
            ?: 0
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32 + statusBarHeight, 32, 48)
        }
        root.addView(title("Cura Mobile — слайсер на CuraEngine"))

        val pick = Button(this).apply { text = "Выбрать STL-модель" }
        pick.setOnClickListener { launchPicker("*/*", REQUEST_PICK_MODEL, "Выбрать STL") }
        root.addView(pick)

        modelInfo = TextView(this).apply {
            text = "Модель: не выбрана"
            textSize = 15f
        }
        root.addView(modelInfo)

        modelPreview = StlPreviewView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 380)
                .also { it.topMargin = 12; it.bottomMargin = 12 }
            setBackgroundColor(Color.rgb(238, 244, 250))
        }
        root.addView(modelPreview)

        // ---- Profiles ----
        root.addView(title("Профиль печати", 17f))
        profileAdapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, profiles.map { it.name }
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        profileSpinner = Spinner(this).apply { adapter = profileAdapter }
        root.addView(profileSpinner)

        profileHint = TextView(this).apply { textSize = 13f }
        root.addView(profileHint)

        val importProfile = Button(this).apply { text = "Импорт профиля с ПК (JSON)" }
        importProfile.setOnClickListener {
            launchPicker("*/*", REQUEST_PICK_PROFILE, "Выбрать профиль")
        }
        root.addView(importProfile)

        val exportProfile = Button(this).apply { text = "Экспорт текущего профиля в Загрузки" }
        exportProfile.setOnClickListener {
            try {
                val json = ProfileManager.exportJson("Cura Mobile", collectSettingsMap())
                saveTextToDownloads("cura-mobile-profile.json", "application/json", json)
                toast("Профиль сохранён в Загрузки")
            } catch (e: Exception) {
                toast("Ошибка экспорта: ${e.message}")
            }
        }
        root.addView(exportProfile)

        // ---- Settings ----
        root.addView(title("Параметры печати", 17f))
        settingsFields["layer_height"] = numberField(root, "Высота слоя, мм", "0.2")
        settingsFields["infill_sparse_density"] = numberField(root, "Заполнение, %", "20")
        settingsFields["wall_line_count"] = numberField(root, "Количество стенок", "2")
        settingsFields["material_print_temperature"] = numberField(root, "Температура сопла, °C", "205")
        settingsFields["material_bed_temperature"] = numberField(root, "Температура стола, °C", "60")
        settingsFields["speed_print"] = numberField(root, "Скорость печати, мм/с", "60")

        profileSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position in profiles.indices) applyProfile(profiles[position])
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        applyProfile(activeProfile)

        sliceButton = Button(this).apply { text = "Слайсить" }
        sliceButton.setOnClickListener { startSlice() }
        root.addView(sliceButton)

        status = TextView(this).apply { textSize = 14f }
        root.addView(status)

        stats = TextView(this).apply {
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
        }
        root.addView(stats)

        val save = Button(this).apply { text = "Сохранить G-code в «Загрузки»" }
        save.setOnClickListener { saveGcode() }
        root.addView(save)

        // ---- Printer ----
        root.addView(title("Подключение к принтеру", 17f))
        printerTypeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_item,
                arrayOf("OctoPrint", "Klipper (Moonraker)")
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        }
        root.addView(printerTypeSpinner)

        printerUrl = EditText(this).apply { hint = "http://192.168.1.50" }
        root.addView(printerUrl)
        printerKey = EditText(this).apply { hint = "API ключ (необязательно)" }
        root.addView(printerKey)
        remoteName = EditText(this).apply { setText("cura-mobile.gcode") }
        root.addView(remoteName)
        startPrintCheck = CheckBox(this).apply {
            text = "Начать печать сразу после загрузки"
            isChecked = true
        }
        root.addView(startPrintCheck)

        val check = Button(this).apply { text = "Проверить соединение" }
        check.setOnClickListener {
            withPrinterClient { it.check() }
        }
        root.addView(check)

        val send = Button(this).apply { text = "Отправить G-code на принтер" }
        send.setOnClickListener { sendToPrinter() }
        root.addView(send)

        val printerState = Button(this).apply { text = "Статус печати" }
        printerState.setOnClickListener {
            withPrinterClient { it.status() }
        }
        root.addView(printerState)

        printerStatus = TextView(this).apply { textSize = 14f }
        root.addView(printerStatus)

        // ---- Layer preview ----
        root.addView(title("Превью слоя", 17f))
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

        status.text = "Подготовка…"
        return ScrollView(this).apply { addView(root) }
    }

    private fun launchPicker(type: String, requestCode: Int, title: String) {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply { this.type = type }
        startActivityForResult(Intent.createChooser(intent, title), requestCode)
    }

    private fun title(text: String, size: Float = 20f): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTypeface(null, Typeface.BOLD)
        setPadding(0, 16, 0, 12)
    }

    private fun numberField(parent: LinearLayout, label: String, value: String): EditText {
        parent.addView(TextView(this).apply {
            text = label
            textSize = 14f
        })
        val field = EditText(this).apply {
            setText(value)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                    android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        parent.addView(field)
        return field
    }

    private fun applyProfile(profile: CuraProfile) {
        activeProfile = profile
        for ((key, value) in profile.settings) {
            settingsFields[key]?.setText(value)
        }
        profileHint.text = if (profile.file == null) {
            "Встроенные параметры"
        } else {
            "Файл: ${profile.file.name} · параметров: ${profile.settings.size}"
        }
    }

    private fun refreshProfiles() {
        profiles = ProfileManager.load(File(filesDir, "profiles")).toMutableList()
        profileAdapter.clear()
        profileAdapter.addAll(profiles.map { it.name })
        profileAdapter.notifyDataSetChanged()
    }

    private fun startSlice() {
        val stl = modelFile
        if (stl == null) {
            toast("Сначала выберите STL-модель")
            return
        }
        val settingsMap = collectSettingsMap()
        val problem = validateSettings(settingsMap)
        if (problem != null) {
            status.text = problem
            toast(problem)
            return
        }

        sliceButton.isEnabled = false
        setSettingsEnabled(false)
        status.text = "Слайсинг… это может занять несколько минут"

        val out = File(filesDir, "output.gcode")
        val definitions = File(filesDir, "definitions/fdmprinter.def.json").absolutePath
        val extruder = File(filesDir, "definitions/fdmextruder.def.json").absolutePath
        val settings = settingsMap.map { "${it.key}=${it.value}" }.toTypedArray()

        Thread {
            val ok = try {
                CuraNative.slice(stl.absolutePath, definitions, extruder, out.absolutePath, settings)
            } catch (e: Throwable) {
                runOnUiThread { status.text = "Ошибка: ${e.message}" }
                false
            }
            runOnUiThread {
                sliceButton.isEnabled = true
                setSettingsEnabled(true)
                if (ok && out.exists() && out.length() > 0) {
                    gcodeFile = out
                    layerPreview.loadGcode(out)
                    val indices = layerPreview.layerIndices
                    layerSeek.max = (indices.size - 1).coerceAtLeast(0)
                    layerSeek.progress = 0
                    val layers = if (indices.isEmpty()) 0 else indices.maxOrNull()!! + 1
                    val seconds = out.useLines { lines ->
                        lines.firstOrNull { it.startsWith(";TIME:") }
                            ?.removePrefix(";TIME:")
                            ?.trim()
                            ?.toLongOrNull()
                    } ?: 0L
                    val time = if (seconds > 0) ", время ~${seconds / 60} мин" else ""
                    stats.text = "Готово: ${out.length() / 1024} КБ G-code, слоёв: $layers$time"
                    status.text = "Слайсинг завершён"
                    if (autoPrint) sendToPrinter()
                } else {
                    status.text = "Слайсинг не удался — подробности в logcat"
                }
            }
        }.start()
    }

    private fun setSettingsEnabled(enabled: Boolean) {
        settingsFields.values.forEach { it.isEnabled = enabled }
    }

    /** Native CuraEngine calls assert()/exit() for invalid values, which kills the app. */
    private fun validateSettings(settings: Map<String, String>): String? {
        fun number(key: String): Float? = settings[key]?.toFloatOrNull()
        fun check(key: String, min: Float, max: Float, label: String): String? {
            val value = number(key)
            return when {
                value == null -> "$label: введите число"
                value < min || value > max -> "$label: допустимо $min–$max"
                else -> null
            }
        }
        return check("layer_height", 0.01f, 1.0f, "Высота слоя, мм")
            ?: check("infill_sparse_density", 0f, 100f, "Заполнение, %")
            ?: check("wall_line_count", 1f, 10f, "Количество стенок")
            ?: check("material_print_temperature", 150f, 350f, "Температура сопла, °C")
            ?: check("material_bed_temperature", 0f, 120f, "Температура стола, °C")
            ?: check("speed_print", 1f, 300f, "Скорость печати, мм/с")
    }

    private fun collectSettings(): Array<String> =
        collectSettingsMap().map { "${it.key}=${it.value}" }.toTypedArray()

    private fun collectSettingsMap(): LinkedHashMap<String, String> {
        val result = LinkedHashMap<String, String>()
        fun field(key: String) = settingsFields[key]?.text?.toString()?.trim().orEmpty()

        val layerHeight = field("layer_height").toFloatOrNull() ?: 0.2f
        val density = field("infill_sparse_density").toFloatOrNull() ?: 20f
        val lineWidth = 0.4f
        result["layer_height"] = "$layerHeight"
        result["resolution"] = "$lineWidth"
        result["infill_sparse_density"] = "$density"
        // 0% infill means "no infill lines": a huge distance, not zero.
        result["infill_line_distance"] = if (density > 0f) "${lineWidth * 100f / density}" else "999999"
        for (key in listOf(
            "wall_line_count", "material_print_temperature",
            "material_bed_temperature", "speed_print"
        )) {
            val value = field(key)
            if (value.isNotEmpty()) result[key] = value
        }
        // Settings from an imported profile override the built-in values.
        result.putAll(activeProfile.settings)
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
            toast("Сначала выполните слайсинг")
            return
        }
        try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, "cura-mobile.gcode")
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Не удалось создать файл")
            contentResolver.openOutputStream(uri).use { output ->
                file.inputStream().use { it.copyTo(output!!) }
            }
            toast("G-code сохранён в Загрузки")
        } catch (e: Exception) {
            toast("Ошибка сохранения: ${e.message}")
        }
    }

    private fun saveTextToDownloads(name: String, mime: String, text: String) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Не удалось создать файл")
        contentResolver.openOutputStream(uri).use { output ->
            output!!.write(text.toByteArray(Charsets.UTF_8))
        }
    }

    private fun withPrinterClient(action: (PrinterClient) -> PrinterResult) {
        val url = printerUrl.text.toString().trim()
        if (url.isBlank()) {
            toast("Укажите адрес принтера")
            return
        }
        val client = PrinterClient(
            url,
            printerKey.text.toString().trim(),
            if (printerTypeSpinner.selectedItemPosition == 0) PrinterType.OCTOPRINT
            else PrinterType.KLIPPER
        )
        printerStatus.text = "Запрос к принтеру…"
        Thread {
            val result = try {
                action(client)
            } catch (e: Exception) {
                PrinterResult(false, e.message ?: "Ошибка")
            }
            runOnUiThread { printerStatus.text = result.message }
        }.start()
    }

    private fun sendToPrinter() {
        val file = gcodeFile
        if (file == null) {
            toast("Сначала выполните слайсинг")
            return
        }
        val url = printerUrl.text.toString().trim()
        if (url.isBlank()) {
            toast("Укажите адрес принтера")
            return
        }
        val client = PrinterClient(
            url,
            printerKey.text.toString().trim(),
            if (printerTypeSpinner.selectedItemPosition == 0) PrinterType.OCTOPRINT
            else PrinterType.KLIPPER
        )
        val name = remoteName.text.toString().trim().ifEmpty { "cura-mobile.gcode" }
        val start = startPrintCheck.isChecked
        printerStatus.text = "Отправка G-code…"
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
