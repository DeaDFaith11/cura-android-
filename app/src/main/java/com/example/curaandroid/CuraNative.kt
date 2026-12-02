package com.example.curaandroid

object CuraNative {
    init {
        System.loadLibrary("cura-android")
    }

    /** Called from CuraEngine on the slicing thread. */
    var progressListener: ((Float) -> Unit)? = null
    var stageListener: ((String) -> Unit)? = null

    @JvmStatic
    fun onProgress(progress: Float) {
        progressListener?.invoke(progress)
    }

    @JvmStatic
    fun onStage(stage: String) {
        stageListener?.invoke(stage)
    }

    /**
     * Runs CuraEngine in-process with command-line style arguments.
     * [settings] entries have the form "key=value".
     */
    @JvmStatic
    external fun slice(
        stlPath: String,
        definitionsPath: String,
        extruderPath: String,
        outputPath: String,
        settings: Array<String>
    ): Boolean

    /** Progress/stage are polled from Kotlin: native hooks must not call JNI. */
    @JvmStatic
    external fun pollProgress(): Float

    @JvmStatic
    external fun pollStage(): String

    @JvmStatic
    external fun engineVersion(): String
}
