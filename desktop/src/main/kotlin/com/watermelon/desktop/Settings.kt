package com.watermelon.desktop

import java.io.File
import java.util.Properties

/** Tiny key/value store in ~/Library/Application Support/Watermelon (or ~/.watermelon on other systems). */
object Settings {
    private val dir: File = File(System.getProperty("user.home"),
        if (System.getProperty("os.name").lowercase().contains("mac")) "Library/Application Support/Watermelon" else ".watermelon"
    ).apply { mkdirs() }
    private val file = File(dir, "settings.properties")
    private val props = Properties().apply { if (file.exists()) runCatching { file.inputStream().use { load(it) } } }

    @Synchronized fun get(k: String, d: String = "") = props.getProperty(k, d)
    @Synchronized fun set(k: String, v: String) { props.setProperty(k, v); runCatching { file.outputStream().use { props.store(it, "Watermelon") } } }
    fun bool(k: String, d: Boolean = false) = get(k, d.toString()).toBoolean()
    fun list(k: String): List<String> = get(k).split('\n').filter { it.isNotBlank() }
    fun setList(k: String, v: Collection<String>) = set(k, v.joinToString("\n"))
}
