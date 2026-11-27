package app.venkat.offkit.engine.ocr

import app.venkat.offkit.engine.OcrLimits
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * The bundled Tesseract models and their installation where Tesseract can open them (it needs a
 * real directory `<datapath>/tessdata/<lang>.traineddata`, not an asset).
 *
 * Each model of [OcrLimits.LANGUAGES] ships as `assets/tessdata/<lang>.traineddata` and is copied
 * into `<root>/tessdata/` (in the app: `noBackupFilesDir/ocr/tessdata/`, private, not backed up)
 * by the `:engine` process: once, and again whenever the installed file's size or SHA-256 differs
 * from [MODELS]. The copy goes to a temporary sibling that is checked against [MODELS] and then
 * renamed over the target, so a half-written model is never used.
 */
object OcrModel {
    /** Expected size and SHA-256 (lower-case hex) of one model. */
    data class Model(val lang: String, val bytes: Long, val sha256: String) {
        val fileName: String get() = "$lang.traineddata"
    }

    /** tessdata_fast tag 4.1.0. `scripts/verify.sh` checks the APK's copy against the same hash. */
    val MODELS: Map<String, Model> = listOf(
        Model("eng", 4_113_088L, "7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2"),
    ).associateBy { it.lang }

    /** Folder of the models inside the APK's assets. */
    const val ASSET_DIR = "tessdata"

    /** Tesseract's language string for [OcrLimits.LANGUAGES] (`eng`, or `eng+deu` and so on). */
    val languageString: String get() = OcrLimits.LANGUAGES.joinToString("+")

    /**
     * Makes sure `<root>/tessdata/` holds every model of [OcrLimits.LANGUAGES] and returns [root]
     * (Tesseract's datapath). [openAsset] opens `tessdata/<lang>.traineddata` from the assets.
     * Throws [IOException] when a model is missing from [MODELS], cannot be copied, or the bundled
     * copy does not match its expected size and hash.
     */
    fun install(root: File, openAsset: (String) -> InputStream): File {
        val dir = File(root, "tessdata")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("cannot create $dir")
        for (lang in OcrLimits.LANGUAGES) {
            val model = MODELS[lang] ?: throw IOException("no model for $lang")
            val target = File(dir, model.fileName)
            if (matches(target, model)) continue
            val tmp = File(dir, model.fileName + ".tmp")
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                var size = 0L
                openAsset("$ASSET_DIR/${model.fileName}").use { input ->
                    FileOutputStream(tmp).use { os ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            size += n
                            if (size > model.bytes) throw IOException("bundled ${model.fileName} is too long")
                            digest.update(buf, 0, n)
                            os.write(buf, 0, n)
                        }
                        os.fd.sync()
                    }
                }
                if (size != model.bytes || hex(digest.digest()) != model.sha256) {
                    throw IOException("bundled ${model.fileName} does not match its hash")
                }
                if (!tmp.renameTo(target)) throw IOException("cannot install ${model.fileName}")
            } finally {
                tmp.delete()
            }
        }
        return root
    }

    /** True when [file] has [model]'s size and SHA-256. */
    fun matches(file: File, model: Model): Boolean {
        if (!file.isFile || file.length() != model.bytes) return false
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            hex(digest.digest()) == model.sha256
        } catch (e: IOException) {
            false
        }
    }

    private fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}
