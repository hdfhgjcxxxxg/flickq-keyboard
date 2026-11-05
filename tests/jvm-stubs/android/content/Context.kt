package android.content
import java.io.File
import android.content.res.AssetManager
open class Context(val root: File) {
    companion object { const val MODE_PRIVATE = 0 }
    val assets = AssetManager(File(root, "app/src/main/assets"))
    val applicationContext: Context get() = this
    val noBackupFilesDir = java.nio.file.Files.createTempDirectory("flickq-regression-").toFile()
    val filesDir = noBackupFilesDir
    private val stores = mutableMapOf<String, SharedPreferences>()
    fun getSharedPreferences(name: String, mode: Int): SharedPreferences = stores.getOrPut(name) { SharedPreferences() }
}
class SharedPreferences {
    private val values = mutableMapOf<String, Any>()
    fun getString(k: String, d: String?): String? = values[k] as? String ?: d
    fun getInt(k: String, d: Int): Int = values[k] as? Int ?: d
    fun getLong(k: String, d: Long): Long = values[k] as? Long ?: d
    fun getBoolean(k: String, d: Boolean): Boolean = values[k] as? Boolean ?: d
    fun edit() = Editor()
    inner class Editor {
        private val writes = mutableMapOf<String, Any>()
        private var clearFirst = false
        fun putString(k: String, v: String): Editor { writes[k] = v; return this }
        fun putInt(k: String, v: Int): Editor { writes[k] = v; return this }
        fun putLong(k: String, v: Long): Editor { writes[k] = v; return this }
        fun putBoolean(k: String, v: Boolean): Editor { writes[k] = v; return this }
        fun clear(): Editor { clearFirst = true; return this }
        fun apply() { if (clearFirst) values.clear(); values.putAll(writes) }
    }
}
