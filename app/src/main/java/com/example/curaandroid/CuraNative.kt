package com.example.curaandroid

object CuraNative {
    init {
        System.loadLibrary("cura-android")
    }

    /**
     * Runs CuraEngine in-process with command-line style arguments.
     * [settings] entries have the form "key=value".
     */
    external fun slice(
        stlPath: String,
        definitionsPath: String,
        extruderPath: String,
        outputPath: String,
        settings: Array<String>
    ): Boolean

    external fun engineVersion(): String
}
