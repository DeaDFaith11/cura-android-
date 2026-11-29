package com.example.curaandroid

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

enum class PrinterType { OCTOPRINT, KLIPPER }

data class PrinterResult(val ok: Boolean, val message: String)

/** Minimal REST client for OctoPrint and Klipper (via Moonraker). */
class PrinterClient(
    baseUrl: String,
    private val apiKey: String,
    private val type: PrinterType
) {
    private val base = baseUrl.trim().trimEnd('/')

    fun check(): PrinterResult = try {
        when (type) {
            PrinterType.OCTOPRINT -> {
                val response = request("GET", "/api/version", null, null)
                ensure(response)
                val json = JSONObject(response.body)
                val server = json.optString("server", "unknown")
                val api = json.optString("api_version", "?")
                PrinterResult(true, "OctoPrint $server (API $api)")
            }
            PrinterType.KLIPPER -> {
                val response = request("GET", "/server/info", null, null)
                ensure(response)
                val result = JSONObject(response.body).optJSONObject("result") ?: JSONObject()
                val host = result.optString("hostname", "Moonraker")
                PrinterResult(true, "Klipper / Moonraker: $host")
            }
        }
    } catch (e: Exception) {
        PrinterResult(false, e.message ?: "Ошибка соединения")
    }

    fun uploadAndPrint(file: File, remoteName: String, startPrint: Boolean): PrinterResult = try {
        when (type) {
            PrinterType.OCTOPRINT -> {
                val (body, contentType) = multipart(file, remoteName, mapOf("select" to "true"))
                val upload = request("POST", "/api/files/local", contentType, body)
                ensure(upload)
                var message = "Загружено на OctoPrint: $remoteName"
                if (startPrint) {
                    val command = "{\"command\":\"start\"}".toByteArray(StandardCharsets.UTF_8)
                    val start = request("POST", "/api/printer/command", "application/json", command)
                    message += if (start.code in 200..299) ", печать запущена"
                    else ", запуск печати не удался (HTTP ${start.code})"
                }
                PrinterResult(true, message)
            }
            PrinterType.KLIPPER -> {
                val (body, contentType) = multipart(file, remoteName, mapOf("root" to "gcodes"))
                val upload = request("POST", "/server/files/upload", contentType, body)
                ensure(upload)
                val json = JSONObject(upload.body)
                val item = json.optJSONObject("item")
                val uploadedName = json.optString("filename", "").ifBlank {
                    item?.optString("path", "") ?: ""
                }.ifBlank { remoteName }
                var message = "Загружено в Klipper: $uploadedName"
                if (startPrint) {
                    val command = JSONObject().put("filename", uploadedName)
                        .toString().toByteArray(StandardCharsets.UTF_8)
                    val start = request("POST", "/printer/print/start", "application/json", command)
                    message += if (start.code in 200..299) ", печать запущена"
                    else ", запуск печати не удался (HTTP ${start.code})"
                }
                PrinterResult(true, message)
            }
        }
    } catch (e: Exception) {
        PrinterResult(false, e.message ?: "Ошибка отправки")
    }

    fun status(): PrinterResult = try {
        when (type) {
            PrinterType.OCTOPRINT -> {
                val response = request("GET", "/api/job", null, null)
                ensure(response)
                val json = JSONObject(response.body)
                val state = json.optString("state", "неизвестно")
                val name = json.optJSONObject("job")?.optJSONObject("file")?.optString("name", "") ?: ""
                val completion = json.optJSONObject("progress")?.optDouble("completion", -1.0) ?: -1.0
                val progress = if (completion >= 0) ", ${(completion * 100).toInt()}%" else ""
                PrinterResult(true, "$state${if (name.isEmpty()) "" else " — $name"}$progress")
            }
            PrinterType.KLIPPER -> {
                val response = request(
                    "GET", "/printer/objects/query?print_stats&virtual_sdcard", null, null
                )
                ensure(response)
                val result = JSONObject(response.body).optJSONObject("result") ?: JSONObject()
                val status = result.optJSONObject("status") ?: JSONObject()
                val stats = status.optJSONObject("print_stats") ?: JSONObject()
                val state = stats.optString("state", "неизвестно")
                val file = stats.optString("filename", "")
                val progress = status.optJSONObject("virtual_sdcard")?.optDouble("progress", -1.0) ?: -1.0
                val percent = if (progress >= 0) ", ${(progress * 100).toInt()}%" else ""
                PrinterResult(true, "$state${if (file.isEmpty()) "" else " — $file"}$percent")
            }
        }
    } catch (e: Exception) {
        PrinterResult(false, e.message ?: "Ошибка запроса статуса")
    }

    private data class Response(val code: Int, val body: String)

    private fun ensure(response: Response) {
        if (response.code !in 200..299) {
            val message = try {
                JSONObject(response.body).optJSONObject("error")?.optString("message")
            } catch (_: Exception) {
                null
            }
            throw IllegalStateException(
                "HTTP ${response.code}: ${message ?: response.body.take(240)}"
            )
        }
    }

    private fun request(
        method: String,
        path: String,
        contentType: String?,
        body: ByteArray?
    ): Response {
        val connection = URL(base + path).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 8000
        connection.readTimeout = 20000
        connection.instanceFollowRedirects = true
        if (apiKey.isNotBlank()) {
            connection.setRequestProperty("X-Api-Key", apiKey)
        }
        if (contentType != null) {
            connection.setRequestProperty("Content-Type", contentType)
        }
        if (body != null) {
            connection.doOutput = true
            connection.outputStream.use { it.write(body) }
        }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() } ?: ""
        connection.disconnect()
        return Response(code, text)
    }

    private fun multipart(
        file: File,
        remoteName: String,
        fields: Map<String, String>
    ): Pair<ByteArray, String> {
        val boundary = "----CuraMobileBoundary${System.currentTimeMillis()}"
        val output = ByteArrayOutputStream()
        fun write(text: String) = output.write(text.toByteArray(StandardCharsets.UTF_8))

        for ((key, value) in fields) {
            write("--$boundary\r\n")
            write("Content-Disposition: form-data; name=\"$key\"\r\n\r\n")
            write("$value\r\n")
        }
        write("--$boundary\r\n")
        write("Content-Disposition: form-data; name=\"file\"; filename=\"$remoteName\"\r\n")
        write("Content-Type: application/octet-stream\r\n\r\n")
        output.write(file.readBytes())
        write("\r\n--$boundary--\r\n")
        return output.toByteArray() to "multipart/form-data; boundary=$boundary"
    }
}
