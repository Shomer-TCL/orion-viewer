package universe.constellation.orion.viewer

import android.app.Activity
import android.content.Context
import android.util.Xml
import android.widget.Toast
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory
import org.xmlpull.v1.XmlSerializer
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.lang.reflect.Modifier

private const val CURRENT_VERSION = 5

private enum class BookStateLoad { LOADED, UNAVAILABLE, FUTURE_VERSION }

fun loadBookParameters(
    activity: Activity,
    filePath: String,
    defaultInitializer: Function1<LastPageInfo, Unit>
): LastPageInfo {
    val idx = filePath.lastIndexOf('/')
    val file = File(filePath)
    /* Named after the book, so a long title (as a percent-encoded uri, say) must be fitted into
       the file name limit: over it the parameters could be neither saved nor loaded. */
    val fileData = fitFileName(filePath.substring(idx + 1) + "." + file.length() + ".xml")
    val restored = LastPageInfo()
    val outcome = try {
        restored.load(activity, fileData)
    } catch (e: Exception) {
        log("Error on restore book options")
        log(e.safeDocumentDiagnostic())
        BookStateLoad.UNAVAILABLE
    }
    val lastPageInfo = if (outcome == BookStateLoad.LOADED) restored else createDefaultLastPageInfo(defaultInitializer)
    // A newer app owns these bytes. All saves already skip a book with no state-file target.
    lastPageInfo.fileData = fileData.takeUnless { outcome == BookStateLoad.FUTURE_VERSION }
    lastPageInfo.openingFileName = filePath
    lastPageInfo.simpleFileName = filePath.substring(idx + 1)
    lastPageInfo.fileSize = file.length()
    return lastPageInfo
}

fun createDefaultLastPageInfo(defaultInitializer: Function1<LastPageInfo, Unit>): LastPageInfo {
    val lastPageInfo = LastPageInfo()
    defaultInitializer.invoke(lastPageInfo)
    return lastPageInfo
}

@Throws(IOException::class)
fun writeValue(serializer: XmlSerializer, name: String?, value: Int) {
    writeValue(serializer, name, value.toString())
}

@Throws(IOException::class)
fun writeValue(serializer: XmlSerializer, name: String?, value: Boolean) {
    writeValue(serializer, name, java.lang.Boolean.toString(value))
}

@Throws(IOException::class)
fun writeValue(serializer: XmlSerializer, name: String?, value: String?) {
    serializer.startTag("", name)
    serializer.attribute("", "value", value)
    serializer.endTag("", name)
}


fun LastPageInfo.save(activity: OrionBaseActivity) {
    val name = fileData ?: return
    log("Saving book parameters")
    var stage: File? = null
    try {
        val target = activity.getFileStreamPath(name)
        val directory = target.absoluteFile.parentFile ?: throw IOException("No book preferences directory")
        val pending = File.createTempFile(".orion-book-state-", ".tmp", directory)
        stage = pending
        OutputStreamWriter(activity.openFileOutput(pending.name, Context.MODE_PRIVATE)).use { writer ->
            val serializer = Xml.newSerializer()
            serializer.setOutput(writer)
            serializer.startDocument("UTF-8", true)
            val nameSpace = ""
            serializer.startTag(nameSpace, "bookParameters")
            serializer.attribute(nameSpace, "version", "" + CURRENT_VERSION)
            val fields = LastPageInfo::class.java.fields
            for (field in fields) {
                try {
                    val modifiers = field.modifiers
                    if (modifiers and (Modifier.TRANSIENT or Modifier.STATIC) == 0) {
                        writeValue(serializer, field.name, field[this].toString())
                    }
                } catch (e: IllegalAccessException) {
                    log(e.safeDocumentDiagnostic())
                }
            }
            serializer.endTag(nameSpace, "bookParameters")
            serializer.endDocument()
        }
        // The old private file is opened neither for truncation nor for a copy fallback.
        if (!pending.renameTo(target)) throw IOException("Couldn't replace saved book preferences")
        stage = null
    } catch (e: IOException) {
        activity.analytics.error(e.safeDocumentDiagnostic(), "Could not save book preferences")
        showBookStateError(activity, "Couldn't save book preferences", e)
    } finally {
        stage?.delete()
    }
}

private fun showBookStateError(activity: Activity, message: String, error: Exception) {
    Toast.makeText(activity, "$message: ${error.message}", Toast.LENGTH_LONG).show()
    log(error.safeDocumentDiagnostic())
}

private fun LastPageInfo.load(activity: Activity, filePath: String): BookStateLoad {
    var reader: InputStreamReader? = null
    try {
        reader = InputStreamReader(activity.openFileInput(filePath))
        val factory = XmlPullParserFactory.newInstance()
        //factory.setNamespaceAware(true);
        val xpp = factory.newPullParser()
        xpp.setInput(reader)
        var fileVersion = -1
        var eventType = xpp.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            if (eventType == XmlPullParser.START_TAG) {
                val name = xpp.name
                if ("bookParameters" == name) {
                    fileVersion = Integer.valueOf(xpp.getAttributeValue("", "version"))
                    if (xpp.depth == 1 && fileVersion > CURRENT_VERSION) return BookStateLoad.FUTURE_VERSION
                } else {
                    try {
                        val rawValue = xpp.getAttributeValue("", "value")
                        val field = javaClass.getField(name)
                        // Keep restore on the same persisted fields as save. Every tag still advances.
                        if (field.modifiers and (Modifier.TRANSIENT or Modifier.STATIC) == 0) {
                            when (field.type) {
                                Int::class.javaPrimitiveType -> field[this] = upgrade(fileVersion, name, Integer.valueOf(rawValue))
                                Boolean::class.javaPrimitiveType -> field[this] = java.lang.Boolean.valueOf(rawValue)
                                // An absent attribute is not a stored String value.
                                String::class.java -> rawValue?.let { field[this] = it }
                                else -> log("Unsupported book preferences field type")
                            }
                        }
                    } catch (e: IllegalAccessException) {
                        log(e.safeDocumentDiagnostic())
                    } catch (e: NoSuchFieldException) {
                        //skip
                        log(e.safeDocumentDiagnostic())
                    } catch (e: NumberFormatException) {
                        log(e.safeDocumentDiagnostic())
                    }
                }
            }
            eventType = xpp.next()
        }
        return BookStateLoad.LOADED
    } catch (e: FileNotFoundException) {
        //do nothing
    } catch (e: XmlPullParserException) {
        showBookStateError(activity, "Couldn't parse book parameters", e)
    } catch (e: IOException) {
        showBookStateError(activity, "Couldn't parse book parameters", e)
    } finally {
        if (reader != null) {
            try {
                reader.close()
            } catch (e: IOException) {
                log(e.safeDocumentDiagnostic())
            }
        }
    }
    return BookStateLoad.UNAVAILABLE
}

fun LastPageInfo.upgrade(fromVersion: Int, name: String, value: Int): Int {
    var value = value
    var localVersion = fromVersion
    if (localVersion < 2) {
        if ("zoom" == name) {
            println("Property $name upgraded")
            localVersion = 2
            value = 0
        }
    }
    if (localVersion < 3) {
        if ("rotation" == name) {
            println("Property $name upgraded")
            localVersion = 3
            value = 0
        }
    }
    if (localVersion < 4) {
        if ("navigation" == name) {
            println("Property $name upgraded")
            localVersion = 4
            if (value == 1) {
                walkOrder = "ACBD"
            }
        }
    }
    if (localVersion < 5) {
        if ("contrast" == name) {
            println("Property $name upgraded")
            localVersion = 5
            value = 100
        }
    }
    return value
}

